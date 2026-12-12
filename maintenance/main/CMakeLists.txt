idf_component_register(SRCS "maintenance.cc" "maintenance_core.cc"
                       INCLUDE_DIRS "."
                       PRIV_REQUIRES nvs_flash esp_wifi esp_event esp_netif
                                     esp_http_server app_update spi_flash
                                     esp_driver_spi esp_driver_gpio esp_timer mbedtls esp_psram
                                     esp-wifi-connect)
target_compile_features(${COMPONENT_LIB} PRIVATE cxx_std_17)
