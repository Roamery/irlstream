package com.irlstream.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.irlstream.app.ui.MainScreen

class MainActivity : ComponentActivity() {
    private lateinit var controller: StreamController
    private var permissionsGranted by mutableStateOf(false)

    // One request for everything: Android shows only one permission dialog at a time and drops a second request.
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { checkPermissions() }

    private val needed = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)

    private fun checkPermissions() {
        permissionsGranted = needed.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestPermissions() {
        val ask = needed.toMutableList()
        // The background notification (with its Stop button) only shows with this; streaming works without it.
        if (Build.VERSION.SDK_INT >= 33) ask += Manifest.permission.POST_NOTIFICATIONS
        val missing = ask.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        controller = (application as IrlStreamApp).controller
        checkPermissions()
        if (savedInstanceState == null) requestPermissions()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                MainScreen(
                    controller = controller,
                    permissionsGranted = permissionsGranted,
                    onRequestPermissions = ::openPermissionRequest,
                )
            }
        }
    }

    /** Asks again; once Android stops asking (denied twice), opens the app's settings page instead. */
    private fun openPermissionRequest() {
        val blocked = needed.any {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED &&
                !shouldShowRequestPermissionRationale(it)
        }
        if (blocked && askedOnce) {
            startActivity(
                android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(android.net.Uri.fromParts("package", packageName, null)),
            )
        } else {
            askedOnce = true
            requestPermissions()
        }
    }

    private var askedOnce = false

    override fun onStart() {
        super.onStart()
        checkPermissions() // granted in the system settings meanwhile
        // Back on screen: the moment Android allows starting the background service, if it is needed.
        controller.updateBackgroundService()
    }

    override fun onDestroy() {
        // While live or with cameras running, everything keeps going without the screen (StreamService).
        if (isFinishing && !controller.needsBackground) controller.release()
        super.onDestroy()
    }
}
