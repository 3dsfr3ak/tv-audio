package local.bravia.root;

public final class Native {
    static {
        System.loadLibrary("braviaroot");
    }

    /** Applies the libdumpstateutil.so page-cache patch (CVE-2022-22706) and
     *  mlocks the patched pages. Returns 0 on success, negative error code. */
    public static native int setup();
}
