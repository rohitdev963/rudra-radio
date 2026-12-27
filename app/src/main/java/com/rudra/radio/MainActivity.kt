package com.rudra.radio

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModelProvider
import com.rudra.radio.ui.PlayerViewModel
import com.rudra.radio.ui.screens.RudraRadioScreen
import com.rudra.radio.ui.theme.RudraRadioTheme

class MainActivity : ComponentActivity() {
    private val vm: PlayerViewModel by lazy {
        ViewModelProvider(this)[PlayerViewModel::class.java]
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            RudraRadioTheme {
                val state by vm.state.collectAsState()

                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission(),
                    onResult = vm::onPermissionResult,
                )
                val folderLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocumentTree(),
                    onResult = vm::onMusicFolderPicked,
                )

                RudraRadioScreen(
                    state = state,
                    vm = vm,
                    onRequestAudioPermission = { permissionLauncher.launch(vm.audioPermissionName()) },
                    onPickMusicFolder = { folderLauncher.launch(null) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.onHostResumed()
    }
}
