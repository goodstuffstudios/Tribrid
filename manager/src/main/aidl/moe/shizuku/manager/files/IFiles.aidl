package moe.shizuku.manager.files;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;

interface IFiles {
    void destroy() = 16777114; // called by the Shizuku server
    // Streams entries, because a big folder doesn't fit in one binder call
    ParcelFileDescriptor list(String path, String query) = 1;
    ParcelFileDescriptor open(String path) = 2;
    // These return null, or why it failed
    String makeFolder(String parent, String name) = 3;
    String rename(String path, String name) = 4;
    String start(int op, in List<String> from, String to, int conflict) = 5;
    Bundle status() = 6;
    void cancel() = 7;
    boolean isFolder(String path) = 8;
    ParcelFileDescriptor scan(String path) = 9;
    // Folder (1 or 0), size and time, or null if it isn't there
    long[] stat(String path) = 10;
    String whyNotWrite(String path) = 11;
    // From 0 = a new file, -1 = at the end
    ParcelFileDescriptor write(String path, long from) = 12;
    // One file, or an empty folder
    String remove(String path) = 13;
    String moveTo(String from, String to) = 14;
    boolean setTime(String path, long time) = 15;
}
