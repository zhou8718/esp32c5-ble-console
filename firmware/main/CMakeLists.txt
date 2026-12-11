idf_component_register(SRCS "main.c" "ble.c"
                       INCLUDE_DIRS "."
                       REQUIRES esp_wifi esp_event esp_netif esp_timer
                                nvs_flash freertos bt esp_driver_tsens)
