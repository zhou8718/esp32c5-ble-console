#pragma once

#include <stdbool.h>

/* BLE control channel: Nordic-UART-style service, one JSON line per reply. */
void ble_console_start(void);

/* True while a BLE client is subscribed/connected (used by the web page). */
bool ble_connected(void);

/* Push an unsolicited event line to the connected client (no-op if none). */
void ble_notify(const char *json);
