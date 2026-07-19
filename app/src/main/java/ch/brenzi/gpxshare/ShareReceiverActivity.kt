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
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Toast
import android.view.Gravity
import android.view.View
import android.graphics.Typeface
import android.text.InputType
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import java.io.File
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.*

class ShareReceiverActivity : AppCompatActivity() {

    private companion object {
        const val TAG = "GPXShare"
        const val BLUETOOTH_PACKAGE = "com.android.bluetooth"
        const val BLUETOOTH_OPP_ACTIVITY = "com.android.bluetooth.opp.BluetoothOppLauncherActivity"
        const val RETRY_DELAY_MS = 3000
    }

    private lateinit var statusText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var coordsText: TextView
    private lateinit var nameField: EditText
    private lateinit var shareButton: Button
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

        progress = ProgressBar(this).apply {
            isIndeterminate = true
            setPadding(0, 24, 0, 24)
        }
        layout.addView(progress)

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

        shareButton = Button(this).apply {
            text = "Share GPX via Bluetooth"
            isEnabled = false
            setOnClickListener { shareGpx() }
        }
        layout.addView(shareButton)

        osmandButton = Button(this).apply {
            text = "Open in OsmAnd"
            isEnabled = false
            setPadding(0, 16, 0, 0)
            setOnClickListener { openInOsmand() }
        }
        layout.addView(osmandButton)

        val footer = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            textSize = 12f
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(48, 16, 48, 24)
            alpha = 0.6f
            text = "GPX Share ${pkgInfo.versionName} (build ${pkgInfo.longVersionCode})\n" +
                "built ${BuildConfig.BUILD_TIME}"
        }

        // ScrollView takes the remaining height (weight 1) so the footer stays
        // pinned to the bottom of the screen.
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        scroll.addView(layout)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll)
            addView(footer)
        }
        setContentView(root)

        // Process the incoming intent
        handleIntent(intent)
    }

    private var extractedLat: Double? = null
    private var extractedLon: Double? = null
    private var gpxFile: File? = null

    // Set on onDestroy to stop the background retry loop when the view closes.
    @Volatile private var stopped = false

    private fun handleIntent(intent: Intent) {
        val rawText = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT) ?: ""
            Intent.ACTION_VIEW -> intent.dataString ?: ""
            else -> ""
        }

        if (rawText.isBlank()) {
            progress.visibility = View.GONE
            statusText.text = "No text received."
            return
        }

        // Keep retrying until we actually have a location or the user leaves the
        // screen (onDestroy sets `stopped`). The share buttons stay disabled and
        // the spinner keeps turning the whole time, so a bogus fallback
        // coordinate can never be shared.
        Thread {
            var attempt = 0
            while (!stopped) {
                attempt++
                val label = if (attempt == 1) "Processing…" else "Retrying… (attempt $attempt)"
                runOnUiThread {
                    if (stopped) return@runOnUiThread
                    progress.visibility = View.VISIBLE
                    statusText.text = "Input:\n$rawText\n\n$label"
                }

                val result = CoordExtractor.extract(rawText)
                if (result == null) {
                    if (!waitBeforeRetry()) break
                    continue
                }

                val coord = result
                runOnUiThread {
                    if (stopped) return@runOnUiThread
                    extractedLat = coord.lat
                    extractedLon = coord.lon

                    val badge = if (coord.viaApi) "🌐 " else ""
                    coordsText.text = "$badge%.6f, %.6f".format(coord.lat, coord.lon)
                    statusText.text = "✓ ${coord.name}\n\nSource: ${coord.source}"

                    nameField.setText(coord.name)
                    nameField.isEnabled = true
                    nameField.requestFocus()

                    gpxFile = null
                    shareButton.isEnabled = true
                    osmandButton.isEnabled = true
                    progress.visibility = View.GONE
                }
                break
            }
        }.start()
    }

    /** Sleep up to RETRY_DELAY_MS between attempts; returns false if we should stop. */
    private fun waitBeforeRetry(): Boolean {
        var slept = 0
        while (slept < RETRY_DELAY_MS && !stopped) {
            try {
                Thread.sleep(200)
            } catch (e: InterruptedException) {
                return false
            }
            slept += 200
        }
        return !stopped
    }

    override fun onDestroy() {
        stopped = true
        super.onDestroy()
    }

    private fun generateGpx(lat: Double, lon: Double, name: String): File {
        val timestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())

        // Name the file after an ASCII slug of the location so it is easy to
        // spot among received files on the naviceiver.
        val slug = Normalizer.normalize(name, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")        // drop accent marks (ü -> u)
            .replace(Regex("[^A-Za-z0-9]+"), "_") // non-alphanumerics -> _
            .take(80)
            .trim('_')
            .ifBlank { "location" }
        val filename = "gpxshare_$slug.gpx"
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

    private fun shareGpx() {
        val lat = extractedLat ?: return
        val lon = extractedLon ?: return
        val name = nameField.text.toString().ifBlank { "Destination" }

        // Generate the GPX on-demand so the user's edits to the name field
        // are reflected in the shared file.
        val file = generateGpx(lat, lon, name)
        gpxFile = file
        val uri = getShareUri(file)

        // The naviceiver accepts GPX only when the OBEX Type header is text/xml;
        // GpxFileProvider.getType() supplies that for the content:// URI.
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/xml"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        // Go straight to Bluetooth's device picker via the OPP launcher; fall
        // back to the system share sheet if it isn't present on this device.
        try {
            val bt = Intent(intent).apply {
                component = ComponentName(BLUETOOTH_PACKAGE, BLUETOOTH_OPP_ACTIVITY)
            }
            Log.i(TAG, "shareGpx: type=${intent.type}, uri=$uri, file=${file.name}")
            startActivity(bt)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "Bluetooth OPP activity not found; opening share sheet", e)
            startActivity(Intent.createChooser(intent, "Share GPX via…"))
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
