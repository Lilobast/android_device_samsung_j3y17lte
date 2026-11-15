/*
 * R: bionic no longer exports the libgcc division-by-zero helper __aeabi_ldiv0, which the
 * stock Pie gpsd imports dynamically. libgcc's default returns its argument (quotient).
 */
long long __aeabi_ldiv0(long long r) {
    return r;
}

int __aeabi_idiv0(int r) {
    return r;
}
