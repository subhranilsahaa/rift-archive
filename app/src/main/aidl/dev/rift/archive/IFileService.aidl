package dev.rift.archive;
import android.os.ParcelFileDescriptor;
interface IFileService {
    String execute(String request) = 1;
    ParcelFileDescriptor openFile(String path) = 2;
    void destroy() = 16777114;
}
