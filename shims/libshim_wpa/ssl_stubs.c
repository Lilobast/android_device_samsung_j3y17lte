/*
 * The stock Samsung wpa_supplicant links against BoringSSL functions that the
 * LineageOS 16.0 BoringSSL doesn't export. They are only used for EAP-FAST
 * (PAC-based session tickets). Report failure so EAP-FAST is cleanly
 * unsupported; WPA/WPA2-PSK, SAE and other EAP methods are unaffected.
 */
#include <stddef.h>

typedef struct ssl_st SSL;

int SSL_set_session_secret_cb(SSL *ssl, void *cb, void *arg) {
    (void)ssl; (void)cb; (void)arg;
    return 0;
}

int SSL_set_session_ticket_ext(SSL *ssl, void *ext_data, int ext_len) {
    (void)ssl; (void)ext_data; (void)ext_len;
    return 0;
}

int SSL_set_session_ticket_ext_cb(SSL *ssl, void *cb, void *arg) {
    (void)ssl; (void)cb; (void)arg;
    return 0;
}
