/*
 * The stock Samsung libaudioroute.so calls mixer_update() from Samsung's
 * libtinyalsa to re-read the mixer controls. AOSP tinyalsa doesn't have it.
 * The control list on this codec is static, so reporting "nothing changed"
 * is enough for the audio HAL to load and route audio.
 */
struct mixer;

int mixer_update(struct mixer *mixer) {
    (void)mixer;
    return 0;
}
