package com.xiaocan.sentinel.dual;

/** Access under the CloudSync class lock. Keep one trailing read per burst. */
final class CloudWake {
    private boolean busy, dirty;
    boolean request() {
        if (markIfBusy()) return false;
        busy=true;
        return true;
    }
    boolean markIfBusy() {
        if (busy) dirty=true;
        return busy;
    }
    boolean finish() {
        busy=dirty;
        dirty=false;
        return busy;
    }
}
