#pragma once

#include <stdint.h>
#include <stddef.h>
#include <stdbool.h>
#include "esp_err.h"
#include "esp_wifi_types.h"

int      deauth_channel(void);
bool     deauth_parse_mac(const char *s, uint8_t out[6]);
int      deauth_set_channel(int ch);
int      deauth_set_target(const char *mac);
void     deauth_get_target(uint8_t out[6], bool *set);
void     deauth_clear_target(void);
int      deauth_add_bssid(const char *mac);
int      deauth_add_bssid_ch(const char *mac, int ch);
int      deauth_add_bssid_ex(const char *mac, int ch, const char *ssid);
const char *deauth_bssid_ssid(int idx);
int      deauth_del_bssid(int idx);
void     deauth_clear_bssids(void);
int      deauth_bssid_count(void);
void     deauth_get_bssid(int idx, uint8_t out[6], int *ch);
bool     deauth_running(void);
bool     deauth_is_eapol(void);
void     deauth_set_mode(bool eapol);
uint32_t deauth_sent(void);
int      deauth_start_attack(void);
int      deauth_start_attack_for(int seconds);
void     deauth_stop_attack(void);
esp_err_t deauth_scan(bool full, wifi_ap_record_t **out, uint16_t *n);
int      deauth_verify(const uint8_t bssid[6], int ch, int *rssi_out, int *ch_out);
int      deauth_findsta(const char *macstr, int ch, uint8_t bssid[6], int *found_ch);

/* RSN/PMF inspection (blocking capture, ~1.5 s). */
int      deauth_rsn(const uint8_t bssid[6], int ch, char *akm, size_t akm_len,
                    int *mfpc, int *mfpr);

/* Passive monitor of one client: reports the BSSID/channel it is seen on. */
int      deauth_watch_start(const char *macstr);
void     deauth_watch_stop(void);
bool     deauth_watch_active(void);
bool     deauth_watch_get(uint8_t bssid[6], int *ch, int *rssi);

/* Passive discovery of associated clients (station scan). */
int      deauth_stations_start(void);
int      deauth_stations_start_ch(int ch);
void     deauth_stations_stop(void);
bool     deauth_stations_active(void);
int      deauth_station_count(void);
bool     deauth_get_station(int idx, uint8_t mac[6], uint8_t bssid[6], int *rssi, int *ch,
                            char *ssid, size_t ssid_len);
void     deauth_clear_stations(void);

/* Broadcast deauth: no target MAC needed. */
void     deauth_set_bcast(bool on);
bool     deauth_bcast(void);
void     deauth_set_mix(bool on);
bool     deauth_mix(void);
void     deauth_set_all_sta(bool on);
bool     deauth_all_sta(void);

/* Passive deauth/disassoc detection. */
int      deauth_detect_start(void);
void     deauth_detect_stop(void);
bool     deauth_detect_active(void);

/* Beacon flood (AP iface, one channel). */
int      deauth_beacon_start_auto(int ch, int n);
int      deauth_beacon_start_list(int ch, const char *csv);
void     deauth_beacon_stop(void);
bool     deauth_beacon_active(void);
int      deauth_beacon_ssids(void);
int      deauth_beacon_channel(void);
uint32_t deauth_beacon_total(void);

/* Cumulative count of rejected 802.11 TX attempts. */
uint32_t deauth_tx_fail(void);

/* Discovered clients whose BSSID is in the attack list. */
int      deauth_matched_clients(void);

int      deauth_set_ap_enabled(int on);
bool     deauth_ap_enabled(void);
void     deauth_get_ap(char *ssid, size_t slen, char *pass, size_t plen);

float    deauth_chip_temp(void);
uint32_t deauth_uptime_s(void);
uint32_t deauth_free_heap(void);
uint32_t deauth_min_heap(void);
int      deauth_ap_clients(void);
void     deauth_metrics_json(char *out, size_t cap);

/* Housekeeping. */
int      deauth_set_txpower(int quarter_dbm);   /* 0..80 (0.25 dBm units) */
int      deauth_txpower(void);
void     deauth_set_guard(bool stop_on_disconnect);
bool     deauth_guard(void);
void     deauth_reboot(void);
void     deauth_channels_json(char *out, size_t cap);
const char *deauth_version(void);
