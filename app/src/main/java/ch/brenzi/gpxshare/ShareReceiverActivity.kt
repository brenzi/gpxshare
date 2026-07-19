package ch.brenzi.gpxshare

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.TextView
import android.widget.EditText
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import android.view.Gravity
import android.graphics.Typeface
import android.text.InputType
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

class ShareReceiverActivity : AppCompatActivity() {

    private companion object {
        const val TAG = "GPXShare"
        const val BLUETOOTH_PACKAGE = "com.android.bluetooth"
        const val BLUETOOTH_OPP_ACTIVITY = "com.android.bluetooth.opp.BluetoothOppLauncherActivity"
    }

    private lateinit var statusText: TextView
    private lateinit var coordsText: TextView
    private lateinit var nameField: EditText
    private val btButtons = mutableListOf<Button>()
    private lateinit var osmandButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pkgInfo = packageManager.getPackageInfo(packageName, 0)
        Log.i(TAG, "GPXShare v${pkgInfo.versionName} (build ${pkgInfo.longVersionCode}) starting; intent=${intent?.action}")

        // Build UI programmatically — no XML layout needed
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }

        statusText = TextView(this).apply {
            textSize = 16f
            text = "Extracting coordinates…"
        }
        layout.addView(statusText)

        coordsText = TextView(this).apply {
            textSize = 22f
            typeface = Typeface.MONOSPACE
            setPadding(0, 32, 0, 32)
        }
        layout.addView(coordsText)

        val nameLabel = TextView(this).apply {
            textSize = 14f
            text = "Location name (editable):"
        }
        layout.addView(nameLabel)

        nameField = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = "Destination"
            isEnabled = false
            setPadding(0, 8, 0, 32)
        }
        layout.addView(nameField)

        // --- TEMPORARY INSTRUMENT ---
        // One button per candidate OBEX Type header so we can find which type
        // the naviceiver accepts. The chosen value is what actually goes on the
        // wire (via GpxFileProvider.getType for content:// URIs); the intent's
        // own type does not reach the transfer. null => getType returns null and
        // OPP falls back to the intent type "*/*".
        val btLabel = TextView(this).apply {
            textSize = 14f
            text = "Bluetooth test — try each until OsmAnd opens on the naviceiver:"
            setPadding(0, 16, 0, 8)
        }
        layout.addView(btLabel)

        val candidates = listOf(
            "BT: octet-stream" to "application/octet-stream",
            "BT: text/xml" to "text/xml",
            "BT: gpx+xml" to "application/gpx+xml",
            "BT: */*" to null,
        )
        for ((label, obexType) in candidates) {
            val b = Button(this).apply {
                text = label
                isEnabled = false
                setOnClickListener { sendViaBluetooth(obexType) }
            }
            btButtons.add(b)
            layout.addView(b)
        }

        osmandButton = Button(this).apply {
            text = "Open in OsmAnd"
            isEnabled = false
            setPadding(0, 16, 0, 0)
            setOnClickListener { openInOsmand() }
        }
        layout.addView(osmandButton)

        val scroll = ScrollView(this)
        scroll.addView(layout)
        setContentView(scroll)

        // Process the incoming intent
        handleIntent(intent)
    }

    private var extractedLat: Double? = null
    private var extractedLon: Double? = null
    private var gpxFile: File? = null

    private fun handleIntent(intent: Intent) {
        val rawText = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT) ?: ""
            Intent.ACTION_VIEW -> intent.dataString ?: ""
            else -> ""
        }

        if (rawText.isBlank()) {
            statusText.text = "No text received."
            return
        }

        statusText.text = "Input:\n$rawText\n\nProcessing…"

        // Run extraction in background (may need network for short URL resolution)
        Thread {
            val result = CoordExtractor.extract(rawText)
            runOnUiThread {
                if (result != null) {
                    extractedLat = result.lat
                    extractedLon = result.lon

                    coordsText.text = "%.6f, %.6f".format(result.lat, result.lon)
                    statusText.text = "✓ ${result.name}\n\nSource: ${result.source}"

                    nameField.setText(result.name)
                    nameField.isEnabled = true
                    nameField.requestFocus()

                    gpxFile = null
                    btButtons.forEach { it.isEnabled = true }
                    osmandButton.isEnabled = true
                } else {
                    statusText.text = "✗ Could not extract coordinates from:\n\n$rawText"
                    coordsText.text = ""
                }
            }
        }.start()
    }

    private fun generateGpx(lat: Double, lon: Double, name: String): File {
        val timestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())

        val filename = "nav_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.gpx"
        val file = File(cacheDir, filename)

        // Escape XML special chars in name
        val safeName = name
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")

        file.writeText("""<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" creator="GPXShare"
     xmlns="http://www.topografix.com/GPX/1/1">
  <wpt lat="$lat" lon="$lon">
    <name>$safeName</name>
    <time>$timestamp</time>
  </wpt>
</gpx>
""")
        return file
    }

    private fun getShareUri(file: File): Uri {
        return FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
    }

    private fun sendViaBluetooth(obexType: String?) {
        val lat = extractedLat ?: return
        val lon = extractedLon ?: return
        val name = nameField.text.toString().ifBlank { "Destination" }

        // Generate the GPX on-demand so the user's edits to the name field
        // are reflected in the shared file.
        val file = generateGpx(lat, lon, name)
        gpxFile = file
        val uri = getShareUri(file)

        // This is the value the OBEX Type header carries on the wire. For a
        // content:// URI, Bluetooth OPP reads it from GpxFileProvider.getType,
        // NOT from the intent's type — so this is the only lever that matters.
        GpxFileProvider.typeOverride = obexType
        val intentType = obexType ?: "*/*"

        // Target BluetoothOppLauncherActivity directly so arbitrary types are
        // not filtered out by the OPP intent-filter (octet-stream / gpx+xml /
        // */* do not match it).
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = intentType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            component = ComponentName(BLUETOOTH_PACKAGE, BLUETOOTH_OPP_ACTIVITY)
        }
        Log.i(TAG, "TEST obexType=${obexType ?: "null(->intent)"} intentType=$intentType uri=$uri file=${file.name}")
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "Bluetooth OPP activity not found", e)
            Toast.makeText(this, "Bluetooth OPP not available on this device", Toast.LENGTH_LONG).show()
        }
    }

    private fun openInOsmand() {
        val lat = extractedLat ?: return
        val lon = extractedLon ?: return
        val name = nameField.text.toString().ifBlank { "Destination" }

        // Try OsmAnd's geo intent first
        val geoUri = Uri.parse("geo:$lat,$lon?q=$lat,$lon($name)")
        val geoIntent = Intent(Intent.ACTION_VIEW, geoUri).apply {
            // Try OsmAnd+ first, then free OsmAnd
            setPackage("net.osmand.plus")
        }

        try {
            startActivity(geoIntent)
        } catch (e: Exception) {
            // Fall back to free version
            try {
                geoIntent.setPackage("net.osmand")
                startActivity(geoIntent)
            } catch (e2: Exception) {
                // Fall back to any geo handler
                try {
                    val fallback = Intent(Intent.ACTION_VIEW, geoUri)
                    startActivity(fallback)
                } catch (e3: Exception) {
                    Toast.makeText(this, "No map app found", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
