package ch.brenzi.gpxshare

import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider

class GpxFileProvider : FileProvider() {
    companion object {
        // TEMPORARY INSTRUMENT: the MIME type getType() should return, set by
        // ShareReceiverActivity right before each Bluetooth send. This value
        // becomes the OBEX Type header on the wire via:
        //   BluetoothOppSendFileInfo.generateFileInfo() ->
        //     contentResolver.getType(uri)  (for content:// URIs)
        //   BluetoothOppObexClientSession.sendFile() ->
        //     request.setHeader(HeaderSet.TYPE, fileInfo.mMimetype)
        // A null value makes OPP fall back to the intent's own type.
        @Volatile
        var typeOverride: String? = null
    }

    override fun getType(uri: Uri): String? {
        val t = typeOverride
        Log.i("GPXShare", "GpxFileProvider.getType($uri) -> ${t ?: "null (OPP falls back to intent type)"}")
        return t
    }
}
