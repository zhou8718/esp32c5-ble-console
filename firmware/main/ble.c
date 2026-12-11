/* BLE control channel (protocol v2).
 *
 * Framing: one newline-terminated JSON object per reply. A request may carry
 * an optional "@<id> " prefix; the reply then echoes "id":<id> so the client
 * can pair replies with requests and ignore late/duplicate lines.
 */

#include <string.h>
#include <stdio.h>
#include <stdlib.h>

#include "esp_log.h"
#include "esp_system.h"
#include "esp_timer.h"
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "host/ble_hs.h"
#include "host/util/util.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "freertos/queue.h"
#include "freertos/semphr.h"

#include "ble.h"
#include "control.h"

static const char *TAG = "ble";

#define BLE_DEV_NAME "c5-deauth"

/* 6E400001-B5A3-F393-E0A9-E50E24DCCA9E (Nordic UART) */
static const ble_uuid128_t s_svc_uuid  = BLE_UUID128_INIT(
    0x9e, 0xca, 0xdc, 0x24, 0x0e, 0xe5, 0xa9, 0xe0,
    0x93, 0xf3, 0xa3, 0xb5, 0x01, 0x00, 0x40, 0x6e);
static const ble_uuid128_t s_rx_uuid = BLE_UUID128_INIT(
    0x9e, 0xca, 0xdc, 0x24, 0x0e, 0xe5, 0xa9, 0xe0,
    0x93, 0xf3, 0xa3, 0xb5, 0x02, 0x00, 0x40, 0x6e);
static const ble_uuid128_t s_tx_uuid = BLE_UUID128_INIT(
    0x9e, 0xca, 0xdc, 0x24, 0x0e, 0xe5, 0xa9, 0xe0,
    0x93, 0xf3, 0xa3, 0xb5, 0x03, 0x00, 0x40, 0x6e);

static uint16_t s_tx_handle;
static uint16_t s_conn = BLE_HS_CONN_HANDLE_NONE;
static uint8_t s_own_addr_type;

static QueueHandle_t s_cmdq;
static int s_reply_id = -1;
static SemaphoreHandle_t s_tx_lock;
static volatile bool s_tele_reset = true;

/* ---------------- helpers ---------------- */

static void mac_str(char *out, size_t on, const uint8_t m[6])
{
    snprintf(out, on, "%02x:%02x:%02x:%02x:%02x:%02x",
             m[0], m[1], m[2], m[3], m[4], m[5]);
}

static void json_escape(char *dst, size_t cap, const char *s)
{
    size_t o = 0;
    for (const unsigned char *p = (const unsigned char *)s; *p && o + 6 < cap; p++) {
        if (*p == '"' || *p == '\\') {
            dst[o++] = '\\';
            dst[o++] = (char)*p;
        } else if (*p < 0x20) {
            o += (size_t)snprintf(dst + o, cap - o, "\\u%04x", *p);
        } else {
            dst[o++] = (char)*p;
        }
    }
    dst[o] = '\0';
}

static const char *auth_str(wifi_auth_mode_t m)
{
    switch (m) {
    case WIFI_AUTH_OPEN: return "OPEN";
    case WIFI_AUTH_WEP: return "WEP";
    case WIFI_AUTH_WPA_PSK: return "WPA";
    case WIFI_AUTH_WPA2_PSK: return "WPA2";
    case WIFI_AUTH_WPA_WPA2_PSK: return "WPA/WPA2";
    case WIFI_AUTH_WPA2_ENTERPRISE: return "WPA2-ENT";
    case WIFI_AUTH_WPA3_PSK: return "WPA3";
    case WIFI_AUTH_WPA2_WPA3_PSK: return "WPA2/WPA3";
    case WIFI_AUTH_WAPI_PSK: return "WAPI";
    case WIFI_AUTH_OWE: return "OWE";
    case WIFI_AUTH_WPA3_ENT_192: return "WPA3-ENT192";
    case WIFI_AUTH_DPP: return "DPP";
    case WIFI_AUTH_WPA3_ENTERPRISE: return "WPA3-ENT";
    case WIFI_AUTH_WPA2_WPA3_ENTERPRISE: return "WPA2/WPA3-ENT";
    case WIFI_AUTH_WPA_ENTERPRISE: return "WPA-ENT";
    default: return "?";
    }
}

bool ble_connected(void)
{
    return s_conn != BLE_HS_CONN_HANDLE_NONE;
}

/* ---------------- notify ---------------- */

static void notify_line_locked(const char *msg)
{
    if (s_conn == BLE_HS_CONN_HANDLE_NONE) {
        return;
    }
    uint16_t mtu = ble_att_mtu(s_conn);
    if (mtu < 23) {
        mtu = 23;
    }
    /* Never trust a large reported MTU: some controllers cap the notification
     * payload at 245 bytes and silently truncate longer ones (observed on
     * Android 17 / HyperOS). 200 bytes always fits. */
    size_t room = (mtu > 203) ? 200 : (size_t)mtu - 3;
    size_t len = strlen(msg);
    size_t done = 0;
    while (done < len) {
        size_t n = len - done;
        if (n > room) {
            n = room;
        }
        int rc = -1;
        for (int attempt = 0; attempt < 8; attempt++) {
            struct os_mbuf *om = ble_hs_mbuf_from_flat(msg + done, (uint16_t)n);
            if (!om) {
                vTaskDelay(pdMS_TO_TICKS(10));
                continue;
            }
            rc = ble_gatts_notify_custom(s_conn, s_tx_handle, om);
            if (rc == 0) {
                break;
            }
            vTaskDelay(pdMS_TO_TICKS(10));
        }
        if (rc != 0) {
            return;
        }
        done += n;
        /* Generous gap: a follow-up notification issued while the previous one
         * is still queued is dropped by the controller. */
        vTaskDelay(pdMS_TO_TICKS(25));
    }
    struct os_mbuf *tail = ble_hs_mbuf_from_flat("\n", 1);
    if (tail) {
        ble_gatts_notify_custom(s_conn, s_tx_handle, tail);
    }
}

/* One producer at a time: telemetry and command replies must not interleave. */
static void notify_line(const char *msg)
{
    if (s_tx_lock) {
        xSemaphoreTake(s_tx_lock, portMAX_DELAY);
    }
    notify_line_locked(msg);
    if (s_tx_lock) {
        xSemaphoreGive(s_tx_lock);
    }
}

void ble_notify(const char *json)
{
    notify_line(json);
}

/* Reply helper: prepend "id":<n> when the request carried one. */
static void reply(const char *json)
{
    if (s_reply_id < 0) {
        notify_line(json);
        return;
    }
    char tmp[2400];
    snprintf(tmp, sizeof(tmp), "{\"id\":%d,%s", s_reply_id, json[0] == '{' ? json + 1 : json);
    notify_line(tmp);
}

/* ---------------- state ---------------- */

static void build_state(char *out, size_t cap)
{
    char tgt[20] = "";
    uint8_t t[6];
    bool tset = false;
    deauth_get_target(t, &tset);
    if (tset) {
        mac_str(tgt, sizeof(tgt), t);
    }

    char metrics[192];
    deauth_metrics_json(metrics, sizeof(metrics));

    int n = snprintf(out, cap,
                     "{\"ok\":true,\"ch\":%d,\"ap\":%d,\"mode\":\"%s\","
                     "\"running\":%d,\"sent\":%lu,\"tset\":%d,\"target\":\"%s\",%s,"
                     "\"watch\":%d,\"txp\":%d,\"guard\":%d,\"ver\":\"%s\",\"bssids\":[",
                     deauth_channel(), deauth_ap_enabled() ? 1 : 0,
                     deauth_is_eapol() ? "eapol" : "deauth",
                     deauth_running() ? 1 : 0, (unsigned long)deauth_sent(),
                     tset ? 1 : 0, tset ? tgt : "", metrics,
                     deauth_watch_active() ? 1 : 0, deauth_txpower(),
                     deauth_guard() ? 1 : 0, deauth_version());

    for (int i = 0; i < deauth_bssid_count() && (size_t)n < cap - 64; i++) {
        uint8_t m[6];
        int ch = 0;
        char ms[20];
        deauth_get_bssid(i, m, &ch);
        mac_str(ms, sizeof(ms), m);
        n += snprintf(out + n, cap - (size_t)n, "%s{\"mac\":\"%s\",\"ch\":%d}",
                      i ? "," : "", ms, ch);
    }
    snprintf(out + n, cap - (size_t)n, "]}");
}

/* ---------------- command dispatch ---------------- */

static void handle_command(const char *cmd, int id)
{
    char out[2048];
    s_reply_id = id;

    if (!strcmp(cmd, "state") || !strcmp(cmd, "status")) {
        build_state(out, sizeof(out));
        reply(out);
        return;
    }
    if (!strcmp(cmd, "ping")) {
        reply("{\"ok\":true}");
        return;
    }
    if (!strcmp(cmd, "ver")) {
        snprintf(out, sizeof(out), "{\"ok\":true,\"ver\":\"%s\"}", deauth_version());
        reply(out);
        return;
    }
    if (!strcmp(cmd, "channels")) {
        deauth_channels_json(out, sizeof(out));
        reply(out);
        return;
    }
    if (!strcmp(cmd, "reboot")) {
        reply("{\"ok\":true}");
        vTaskDelay(pdMS_TO_TICKS(150));
        deauth_reboot();
        return;
    }
    if (!strcmp(cmd, "scan") || !strcmp(cmd, "scan full")) {
        bool full = strstr(cmd, "full") != NULL;
        wifi_ap_record_t *recs = NULL;
        uint16_t n = 0;
        esp_err_t err = deauth_scan(full, &recs, &n);
        if (err != ESP_OK) {
            if (err == ESP_ERR_INVALID_STATE) {
                reply("{\"ok\":false,\"err\":\"stop the attack first\"}");
                return;
            }
            snprintf(out, sizeof(out), "{\"ok\":false,\"err\":\"scan failed: %s\"}",
                     esp_err_to_name(err));
            reply(out);
            return;
        }
        /* Stream one AP per notification: a single 2 KB reply overflows the
         * host mbuf pool and gets truncated mid-JSON. */
        for (int i = 0; i < n; i++) {
            char line[384];
            char ms[20];
            char ssid_e[200];
            mac_str(ms, sizeof(ms), recs[i].bssid);
            json_escape(ssid_e, sizeof(ssid_e), (const char *)recs[i].ssid);
            snprintf(line, sizeof(line),
                     "{\"ok\":true,\"ap\":{\"mac\":\"%s\",\"ch\":%d,\"rssi\":%d,"
                     "\"auth\":\"%s\",\"ssid\":\"%s\"}}",
                     ms, recs[i].primary, recs[i].rssi,
                     auth_str(recs[i].authmode), ssid_e);
            reply(line);
            vTaskDelay(pdMS_TO_TICKS(3));
        }
        free(recs);
        snprintf(out, sizeof(out), "{\"ok\":true,\"done\":1,\"count\":%d}", n);
        reply(out);
        return;
    }
    if (!strncmp(cmd, "verify ", 7)) {
        char ms[20];
        int ch = 0;
        int n = sscanf(cmd + 7, "%19s %d", ms, &ch);
        uint8_t b[6];
        if (n < 1 || !deauth_parse_mac(ms, b)) {
            reply("{\"ok\":false,\"err\":\"bad mac\"}");
            return;
        }
        int rssi = 0, fch = 0;
        int found = deauth_verify(b, ch, &rssi, &fch);
        if (found == -2) {
            reply("{\"ok\":false,\"err\":\"stop the attack first\"}");
            return;
        }
        if (found < 0) {
            reply("{\"ok\":false,\"err\":\"scan failed\"}");
            return;
        }
        snprintf(out, sizeof(out), "{\"ok\":true,\"found\":%d,\"rssi\":%d,\"ch\":%d}",
                 found, rssi, fch);
        reply(out);
        return;
    }
    if (!strncmp(cmd, "rsn ", 4)) {
        char ms[20];
        int ch = deauth_channel();
        int n = sscanf(cmd + 4, "%19s %d", ms, &ch);
        uint8_t bssid[6];
        if (n < 1 || !deauth_parse_mac(ms, bssid)) {
            reply("{\"ok\":false,\"err\":\"bad mac\"}");
            return;
        }
        char akm[128];
        int mfpc = 0, mfpr = 0;
        int rc = deauth_rsn(bssid, ch, akm, sizeof(akm), &mfpc, &mfpr);
        if (rc == -2) {
            reply("{\"ok\":false,\"err\":\"stop the attack first\"}");
            return;
        }
        if (rc != 0) {
            reply("{\"ok\":false,\"err\":\"no beacon captured\"}");
            return;
        }
        char akm_e[256];
        json_escape(akm_e, sizeof(akm_e), akm);
        snprintf(out, sizeof(out),
                 "{\"ok\":true,\"bssid\":\"%s\",\"akm\":\"%s\",\"mfpc\":%d,\"mfpr\":%d,"
                 "\"pmf\":%d}", ms, akm_e, mfpc, mfpr, (mfpc || mfpr) ? 1 : 0);
        reply(out);
        return;
    }
    if (!strcmp(cmd, "stations clear")) {
        deauth_clear_stations();
        reply("{\"ok\":true}");
        return;
    }
    if (!strcmp(cmd, "stations stop")) {
        deauth_stations_stop();
        reply("{\"ok\":true}");
        return;
    }
    if (!strncmp(cmd, "stations", 8)) {
        int ch = atoi(cmd + 8);
        int rc = deauth_stations_start_ch(ch);
        if (rc == -1) {
            reply("{\"ok\":false,\"err\":\"stop the attack first\"}");
            return;
        }
        if (rc != 0) {
            reply("{\"ok\":false,\"err\":\"cannot start station scan\"}");
            return;
        }
        vTaskDelay(pdMS_TO_TICKS(12000));  /* find channels, then dwell 360 ms each */
        deauth_stations_stop();
        int n = deauth_station_count();
        for (int i = 0; i < n; i++) {
            uint8_t m[6], b[6];
            int rssi = 0, ch = 0;
            char line[420], ms[20], bs[20], ss[80], ssid_e[200];
            if (!deauth_get_station(i, m, b, &rssi, &ch, ss, sizeof(ss))) {
                continue;
            }
            mac_str(ms, sizeof(ms), m);
            mac_str(bs, sizeof(bs), b);
            json_escape(ssid_e, sizeof(ssid_e), ss);
            snprintf(line, sizeof(line),
                     "{\"ok\":true,\"sta\":{\"mac\":\"%s\",\"bssid\":\"%s\",\"rssi\":%d,"
                     "\"ch\":%d,\"s\":\"%s\"}}",
                     ms, bs, rssi, ch, ssid_e);
            reply(line);
            vTaskDelay(pdMS_TO_TICKS(3));
        }
        snprintf(out, sizeof(out), "{\"ok\":true,\"done\":1,\"count\":%d}", n);
        reply(out);
        return;
    }
    if (!strncmp(cmd, "bcast ", 6)) {
        deauth_set_bcast(!strcmp(cmd + 6, "on"));
        snprintf(out, sizeof(out), "{\"ok\":true,\"bc\":%d}", deauth_bcast() ? 1 : 0);
        reply(out);
        return;
    }
    if (!strncmp(cmd, "mix ", 4)) {
        deauth_set_mix(!strcmp(cmd + 4, "on"));
        snprintf(out, sizeof(out), "{\"ok\":true,\"mx\":%d}", deauth_mix() ? 1 : 0);
        reply(out);
        return;
    }
    if (!strncmp(cmd, "allsta ", 7)) {
        deauth_set_all_sta(!strcmp(cmd + 7, "on"));
        snprintf(out, sizeof(out), "{\"ok\":true,\"as\":%d}", deauth_all_sta() ? 1 : 0);
        reply(out);
        return;
    }
    if (!strncmp(cmd, "detect ", 7)) {
        if (!strcmp(cmd + 7, "on")) {
            int rc = deauth_detect_start();
            if (rc == -1) {
                reply("{\"ok\":false,\"err\":\"stop the attack first\"}");
            } else if (rc != 0) {
                reply("{\"ok\":false,\"err\":\"cannot start detection\"}");
            } else {
                reply("{\"ok\":true,\"dt\":1}");
            }
        } else {
            deauth_detect_stop();
            reply("{\"ok\":true,\"dt\":0}");
        }
        return;
    }
    if (!strncmp(cmd, "ap ", 3)) {
        int on = !strcmp(cmd + 3, "on");
        int rc = deauth_set_ap_enabled(on);
        if (rc == 0) {
            snprintf(out, sizeof(out), "{\"ok\":true,\"ap\":%d}", on ? 1 : 0);
            reply(out);
        } else {
            reply("{\"ok\":false,\"err\":\"stop the attack first\"}");
        }
        return;
    }
    if (!strncmp(cmd, "beacon ", 7)) {
        const char *p = cmd + 7;
        if (!strcmp(p, "stop")) {
            deauth_beacon_stop();
            reply("{\"ok\":true,\"bcn\":0}");
            return;
        }
        if (!strncmp(p, "start ", 6)) {
            p += 6;
            int ch = atoi(p);
            const char *sp = strchr(p, ' ');
            while (sp && *sp == ' ') {
                sp++;
            }
            int rc;
            if (!sp || !*sp) {
                reply("{\"ok\":false,\"err\":\"usage: beacon start <ch> auto <n>|<ssid,...>\"}");
                return;
            }
            if (!strncmp(sp, "auto ", 5)) {
                rc = deauth_beacon_start_auto(ch, atoi(sp + 5));
            } else {
                rc = deauth_beacon_start_list(ch, sp);
            }
            if (rc == 0) {
                snprintf(out, sizeof(out),
                         "{\"ok\":true,\"bcn\":1,\"bcs\":%d,\"bch\":%d}",
                         deauth_beacon_ssids(), deauth_beacon_channel());
                reply(out);
            } else {
                reply("{\"ok\":false,\"err\":\"beacon start failed\"}");
            }
            return;
        }
        reply("{\"ok\":false,\"err\":\"usage: beacon start <ch> auto <n> | beacon stop\"}");
        return;
    }
    if (!strncmp(cmd, "findsta ", 8)) {
        uint8_t bssid[6];
        int fch = 0;
        int rc = deauth_findsta(cmd + 8, 0, bssid, &fch);
        if (rc < 0) {
            reply("{\"ok\":false,\"err\":\"bad mac\"}");
        } else if (rc == 0) {
            reply("{\"ok\":false,\"err\":\"STA not seen\"}");
        } else {
            char bs[20];
            mac_str(bs, sizeof(bs), bssid);
            snprintf(out, sizeof(out), "{\"ok\":true,\"bssid\":\"%s\",\"ch\":%d}", bs, fch);
            reply(out);
        }
        return;
    }
    if (!strncmp(cmd, "watch", 5)) {
        if (!strcmp(cmd, "watch stop")) {
            deauth_watch_stop();
            reply("{\"ok\":true,\"watch\":0}");
            return;
        }
        if (!strncmp(cmd, "watch ", 6)) {
            int rc = deauth_watch_start(cmd + 6);
            if (rc == -1) {
                reply("{\"ok\":false,\"err\":\"bad mac\"}");
            } else if (rc == -2) {
                reply("{\"ok\":false,\"err\":\"stop the attack first\"}");
            } else if (rc != 0) {
                reply("{\"ok\":false,\"err\":\"cannot start monitor\"}");
            } else {
                reply("{\"ok\":true,\"watch\":1}");
            }
            return;
        }
        reply("{\"ok\":false,\"err\":\"usage: watch <mac>|watch stop\"}");
        return;
    }
    if (!strcmp(cmd, "target clear")) {
        deauth_clear_target();
        reply("{\"ok\":true}");
        return;
    }
    if (!strncmp(cmd, "target ", 7)) {
        reply(deauth_set_target(cmd + 7) == 0 ? "{\"ok\":true}"
                                              : "{\"ok\":false,\"err\":\"bad mac\"}");
        return;
    }
    if (!strncmp(cmd, "bssid ", 6)) {
        const char *p = cmd + 6;
        char mac[20];
        int mi = 0;
        while (*p && *p != ' ' && mi < 19) {
            mac[mi++] = *p++;
        }
        mac[mi] = '\0';
        while (*p == ' ') {
            p++;
        }
        int c = 0;
        if (*p >= '0' && *p <= '9') {
            c = atoi(p);
            while (*p && *p != ' ') {
                p++;
            }
        }
        while (*p == ' ') {
            p++;
        }
        if (!mi) {
            reply("{\"ok\":false,\"err\":\"usage: bssid <mac> [ch] [ssid]\"}");
            return;
        }
        int rc = deauth_add_bssid_ex(mac, c, p);
        if (rc == -1) {
            reply("{\"ok\":false,\"err\":\"bad mac\"}");
        } else if (rc == -2) {
            reply("{\"ok\":false,\"err\":\"bssid list full\"}");
        } else if (rc == -3) {
            reply("{\"ok\":false,\"err\":\"bssid must be on the AP channel\"}");
        } else {
            snprintf(out, sizeof(out), "{\"ok\":true,\"count\":%d}", deauth_bssid_count());
            reply(out);
        }
        return;
    }
    if (!strncmp(cmd, "del ", 4)) {
        reply(deauth_del_bssid(atoi(cmd + 4)) == 0 ? "{\"ok\":true}"
                                                   : "{\"ok\":false,\"err\":\"bad index\"}");
        return;
    }
    if (!strcmp(cmd, "clear")) {
        deauth_clear_bssids();
        reply("{\"ok\":true}");
        return;
    }
    if (!strncmp(cmd, "mode ", 5)) {
        if (deauth_running()) {
            reply("{\"ok\":false,\"err\":\"stop the attack first\"}");
            return;
        }
        deauth_set_mode(strcmp(cmd + 5, "eapol") == 0);
        reply("{\"ok\":true}");
        return;
    }
    if (!strncmp(cmd, "start", 5)) {
        int sec = 0;
        if (cmd[5] == ' ') {
            sec = atoi(cmd + 6);
        }
        int rc = deauth_start_attack_for(sec);
        if (rc == -1) {
            reply("{\"ok\":false,\"err\":\"set a target first\"}");
        } else if (rc == -5) {
            reply("{\"ok\":false,\"err\":\"add at least one bssid first\"}");
        } else if (rc == -2) {
            reply("{\"ok\":false,\"err\":\"already running\"}");
        } else if (rc == -3) {
            reply("{\"ok\":false,\"err\":\"stop beacon first\"}");
        } else if (rc != 0) {
            reply("{\"ok\":false,\"err\":\"start failed\"}");
        } else {
            reply("{\"ok\":true}");
        }
        return;
    }
    if (!strcmp(cmd, "stop")) {
        deauth_stop_attack();
        reply("{\"ok\":true}");
        return;
    }
    if (!strncmp(cmd, "ch ", 3)) {
        int rc = deauth_set_channel(atoi(cmd + 3));
        if (rc == -1) {
            reply("{\"ok\":false,\"err\":\"bad channel\"}");
        } else if (rc == -2) {
            reply("{\"ok\":false,\"err\":\"stop the attack first\"}");
        } else if (rc != 0) {
            reply("{\"ok\":false,\"err\":\"channel switch failed\"}");
        } else {
            snprintf(out, sizeof(out), "{\"ok\":true,\"ch\":%d}", deauth_channel());
            reply(out);
        }
        return;
    }
    if (!strncmp(cmd, "ap ", 3)) {
        int on = !strcmp(cmd + 3, "on");
        if (deauth_set_ap_enabled(on) != 0) {
            reply("{\"ok\":false,\"err\":\"stop the attack first\"}");
            return;
        }
        snprintf(out, sizeof(out), "{\"ok\":true,\"ap\":%d}", on ? 1 : 0);
        reply(out);
        return;
    }
    if (!strncmp(cmd, "txp ", 4)) {
        int v = atoi(cmd + 4);
        if (deauth_set_txpower(v) != 0) {
            reply("{\"ok\":false,\"err\":\"txp must be 0..80 (0.25 dBm)\"}");
            return;
        }
        snprintf(out, sizeof(out), "{\"ok\":true,\"txp\":%d}", v);
        reply(out);
        return;
    }
    if (!strncmp(cmd, "guard ", 6)) {
        deauth_set_guard(!strcmp(cmd + 6, "on"));
        snprintf(out, sizeof(out), "{\"ok\":true,\"guard\":%d}", deauth_guard() ? 1 : 0);
        reply(out);
        return;
    }
    if (!strcmp(cmd, "help")) {
        reply("{\"ok\":true,\"cmds\":[\"state\",\"scan [full]\",\"rsn <bssid> [ch]\","
              "\"findsta <mac>\",\"watch <mac>|watch stop\",\"target <mac>\","
              "\"bssid <mac> [ch]\",\"del <i>\",\"clear\",\"mode deauth|eapol\","
              "\"start [sec]\",\"stop\",\"ch <n>\",\"ap on|off\",\"txp <0-80>\","
              "\"guard on|off\",\"channels\",\"ver\",\"reboot\"]}");
        return;
    }
    reply("{\"ok\":false,\"err\":\"unknown command\"}");
}

static void cmd_task(void *arg)
{
    char *line = NULL;
    while (1) {
        if (xQueueReceive(s_cmdq, &line, portMAX_DELAY) == pdTRUE && line) {
            const char *p = line;
            int id = -1;
            if (p[0] == '@') {
                char *end = NULL;
                long v = strtol(p + 1, &end, 10);
                if (end && end != p + 1 && *end == ' ') {
                    id = (int)v;
                    p = end + 1;
                }
            }
            handle_command(p, id);
            free(line);
        }
    }
}

/* ---------------- telemetry push ---------------- */

static void telemetry_task(void *arg)
{
    char last_sig[96] = {0};
    uint32_t last_bs_ms = 0;
    while (1) {
        if (ble_connected()) {
            if (s_tele_reset) {
                s_tele_reset = false;
                last_sig[0] = '\0';   /* force a BSSID frame after (re)connect */
            }
            char line[320];
            char tgt[20] = "";
            uint8_t t[6];
            bool ts = false;
            deauth_get_target(t, &ts);
            if (ts) {
                mac_str(tgt, sizeof(tgt), t);
            }
            float tc = deauth_chip_temp();
            char temp_s[12];
            if (tc < -100.0f) {
                snprintf(temp_s, sizeof(temp_s), "null");
            } else {
                snprintf(temp_s, sizeof(temp_s), "%.1f", tc);
            }
            snprintf(line, sizeof(line),
                     "{\"ev\":\"st\",\"run\":%d,\"md\":\"%s\",\"ch\":%d,\"sn\":%lu,"
                     "\"ts\":%d,\"tg\":\"%s\",\"tp\":%s,\"up\":%lu,\"hp\":%lu,\"mh\":%lu,"
                     "\"cl\":%d,\"wt\":%d,\"tx\":%d,\"gd\":%d,\"bc\":%d,\"mx\":%d,\"as\":%d,"
                     "\"mat\":%d,\"dt\":%d,"
                     "\"ap\":%d,\"bcn\":%d,\"bcs\":%d,\"bch\":%d,\"bct\":%lu,\"fail\":%lu,"
                     "\"vr\":\"2.0\"}",
                     deauth_running() ? 1 : 0, deauth_is_eapol() ? "eapol" : "deauth",
                     deauth_channel(), (unsigned long)deauth_sent(), ts ? 1 : 0, tgt,
                     temp_s, (unsigned long)deauth_uptime_s(),
                     (unsigned long)deauth_free_heap(), (unsigned long)deauth_min_heap(),
                     deauth_ap_clients(), deauth_watch_active() ? 1 : 0,
                     deauth_txpower(), deauth_guard() ? 1 : 0,
                     deauth_bcast() ? 1 : 0, deauth_mix() ? 1 : 0,
                     deauth_all_sta() ? 1 : 0,
                     deauth_matched_clients(),
                     deauth_detect_active() ? 1 : 0,
                     deauth_ap_enabled() ? 1 : 0, deauth_beacon_active() ? 1 : 0,
                     deauth_beacon_ssids(), deauth_beacon_channel(),
                     (unsigned long)deauth_beacon_total(),
                     (unsigned long)deauth_tx_fail());
            ble_notify(line);

            char sig[96];
            int o = 0;
            int n = deauth_bssid_count();
            for (int i = 0; i < n && o < 80; i++) {
                uint8_t m[6];
                int c = 0;
                deauth_get_bssid(i, m, &c);
                o += snprintf(sig + o, sizeof(sig) - (size_t)o,
                              "%02x%02x%02x%02x%02x%02x%d;",
                              m[0], m[1], m[2], m[3], m[4], m[5], c);
            }
            if (o > (int)sizeof(sig) - 1) {
                o = (int)sizeof(sig) - 1;
            }
            sig[o] = '\0';
            uint32_t now_ms = (uint32_t)(esp_timer_get_time() / 1000);
            /* A client that connects may still be writing its CCCD when the
             * first frames go out, so resend the list periodically too. */
            bool due = (now_ms - last_bs_ms) > 3000;
            if (strcmp(sig, last_sig) != 0 || due) {
                last_bs_ms = now_ms;
                snprintf(last_sig, sizeof(last_sig), "%s", sig);
                char hdr[40];
                snprintf(hdr, sizeof(hdr), "{\"ev\":\"bs\",\"n\":%d}", n);
                ble_notify(hdr);
                for (int i = 0; i < n; i++) {
                    uint8_t m[6];
                    int c = 0;
                    char l[256];
                    char ssid_e[200];
                    deauth_get_bssid(i, m, &c);
                    json_escape(ssid_e, sizeof(ssid_e), deauth_bssid_ssid(i));
                    snprintf(l, sizeof(l),
                             "{\"ev\":\"b\",\"m\":\"%02x:%02x:%02x:%02x:%02x:%02x\","
                             "\"c\":%d,\"s\":\"%s\"}",
                             m[0], m[1], m[2], m[3], m[4], m[5], c, ssid_e);
                    ble_notify(l);
                }
            }
        }
        vTaskDelay(pdMS_TO_TICKS(1000));
    }
}

/* ---------------- GATT plumbing ---------------- */

static int rx_access(uint16_t conn, uint16_t attr, struct ble_gatt_access_ctxt *ctxt, void *arg)
{
    static char line[256];
    static size_t used;

    if (ctxt->op != BLE_GATT_ACCESS_OP_WRITE_CHR) {
        return BLE_ATT_ERR_UNLIKELY;
    }
    uint16_t len = OS_MBUF_PKTLEN(ctxt->om);
    if (len > sizeof(line) - 1) {
        len = sizeof(line) - 1;
    }
    uint16_t got = 0;
    if (ble_hs_mbuf_to_flat(ctxt->om, line + used, (uint16_t)(sizeof(line) - 1 - used), &got) != 0) {
        return BLE_ATT_ERR_UNLIKELY;
    }
    used += got;
    line[used] = '\0';

    char *nl;
    while ((nl = strchr(line, '\n')) != NULL) {
        *nl = '\0';
        size_t l = strlen(line);
        if (l && line[l - 1] == '\r') {
            line[l - 1] = '\0';
        }
        if (*line) {
            char *copy = strdup(line);
            if (copy && xQueueSend(s_cmdq, &copy, 0) != pdTRUE) {
                free(copy);
            }
        }
        size_t rest = used - (size_t)(nl + 1 - line);
        memmove(line, nl + 1, rest);
        used = rest;
        line[used] = '\0';
    }
    return 0;
}

static int tx_access(uint16_t conn, uint16_t attr, struct ble_gatt_access_ctxt *ctxt, void *arg)
{
    return BLE_ATT_ERR_UNLIKELY;
}

static const struct ble_gatt_chr_def s_chrs[] = {
    {
        .uuid = &s_rx_uuid.u,
        .access_cb = rx_access,
        .flags = BLE_GATT_CHR_F_WRITE | BLE_GATT_CHR_F_WRITE_NO_RSP,
    },
    {
        .uuid = &s_tx_uuid.u,
        .access_cb = tx_access,
        .flags = BLE_GATT_CHR_F_NOTIFY,
        .val_handle = &s_tx_handle,
    },
    { 0 },
};

static const struct ble_gatt_svc_def s_svcs[] = {
    {
        .type = BLE_GATT_SVC_TYPE_PRIMARY,
        .uuid = &s_svc_uuid.u,
        .characteristics = s_chrs,
    },
    { 0 },
};

static void start_advertising(void);

static int gap_event(struct ble_gap_event *event, void *arg)
{
    switch (event->type) {
    case BLE_GAP_EVENT_CONNECT:
        if (event->connect.status == 0) {
            s_conn = event->connect.conn_handle;
            s_tele_reset = true;
            ble_att_set_preferred_mtu(517);
            ESP_LOGI(TAG, "client connected, handle=%d", s_conn);
        } else {
            start_advertising();
        }
        return 0;
    case BLE_GAP_EVENT_DISCONNECT:
        ESP_LOGI(TAG, "client disconnected");
        s_conn = BLE_HS_CONN_HANDLE_NONE;
        /* Safety: never leave the radio jamming after the app goes away. */
        if (deauth_guard()) {
            deauth_stop_attack();
        }
        deauth_watch_stop();
        start_advertising();
        return 0;
    case BLE_GAP_EVENT_ADV_COMPLETE:
        start_advertising();
        return 0;
    default:
        return 0;
    }
}

static void start_advertising(void)
{
    struct ble_hs_adv_fields fields = {0};
    fields.flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP;
    const char *name = BLE_DEV_NAME;
    fields.name = (uint8_t *)name;
    fields.name_len = (uint8_t)strlen(name);
    fields.name_is_complete = 1;
    int rc = ble_gap_adv_set_fields(&fields);
    if (rc != 0) {
        ESP_LOGW(TAG, "adv fields rc=%d", rc);
    }

    struct ble_hs_adv_fields rsp = {0};
    rsp.uuids128 = &s_svc_uuid;
    rsp.num_uuids128 = 1;
    rsp.uuids128_is_complete = 1;
    rc = ble_gap_adv_rsp_set_fields(&rsp);
    if (rc != 0) {
        ESP_LOGW(TAG, "scan rsp rc=%d", rc);
    }

    struct ble_gap_adv_params advp = {0};
    advp.conn_mode = BLE_GAP_CONN_MODE_UND;
    advp.disc_mode = BLE_GAP_DISC_MODE_GEN;
    rc = ble_gap_adv_start(s_own_addr_type, NULL, BLE_HS_FOREVER, &advp, gap_event, NULL);
    if (rc != 0) {
        ESP_LOGW(TAG, "adv start rc=%d", rc);
    }
}

static void on_sync(void)
{
    int rc = ble_hs_util_ensure_addr(0);
    if (rc != 0) {
        ESP_LOGE(TAG, "ensure_addr rc=%d", rc);
        return;
    }
    rc = ble_hs_id_infer_auto(0, &s_own_addr_type);
    if (rc != 0) {
        ESP_LOGE(TAG, "infer_auto rc=%d", rc);
        return;
    }
    start_advertising();
    ESP_LOGI(TAG, "advertising as \"%s\"", BLE_DEV_NAME);
}

static void on_reset(int reason)
{
    ESP_LOGW(TAG, "host reset, reason=%d", reason);
}

static void host_task(void *param)
{
    nimble_port_run();
    nimble_port_freertos_deinit();
}

void ble_console_start(void)
{
    s_cmdq = xQueueCreate(8, sizeof(char *));
    s_tx_lock = xSemaphoreCreateMutex();
    xTaskCreate(cmd_task, "blecmd", 8192, NULL, 5, NULL);
    xTaskCreate(telemetry_task, "tele", 4096, NULL, 4, NULL);

    ESP_ERROR_CHECK(nimble_port_init());
    ble_hs_cfg.sync_cb = on_sync;
    ble_hs_cfg.reset_cb = on_reset;

    ble_svc_gap_init();
    ble_svc_gatt_init();
    ble_svc_gap_device_name_set(BLE_DEV_NAME);

    int rc = ble_gatts_count_cfg(s_svcs);
    ESP_LOGI(TAG, "count_cfg rc=%d", rc);
    rc = ble_gatts_add_svcs(s_svcs);
    ESP_LOGI(TAG, "add_svcs rc=%d", rc);

    nimble_port_freertos_init(host_task);
}
