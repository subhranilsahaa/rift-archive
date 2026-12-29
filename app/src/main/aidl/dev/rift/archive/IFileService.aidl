package dev.rift.archive;
import android.os.ParcelFileDescriptor;
interface IFileService {
    String execute(String request) = 1;
    ParcelFileDescriptor openFile(String path) = 2;
    String writeText(String path, String originalSha256, in ParcelFileDescriptor text) = 3;
    void destroy() = 16777114;
}
