package ch.brenzi.gpxshare

import android.net.Uri
import androidx.core.content.FileProvider

class GpxFileProvider : FileProvider() {
    override fun getType(uri: Uri): String? {
        // The naviceiver's Bluetooth OPP receiver only accepts text/xml for GPX
        // (application/gpx+xml and application/octet-stream are rejected). For a
        // content:// URI this value becomes the OBEX Type header via
        // BluetoothOppSendFileInfo.generateFileInfo() -> contentResolver.getType().
        return "text/xml"
    }
}
