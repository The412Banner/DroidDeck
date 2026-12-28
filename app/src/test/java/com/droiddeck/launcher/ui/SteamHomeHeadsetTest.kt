package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.requestFocus
import com.droiddeck.launcher.glasses.Glasses
import com.droiddeck.launcher.glasses.GlassesState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1200dp-h752dp-land", application = android.app.Application::class)
class SteamHomeHeadsetTest {
    @get:Rule val compose = createRobolectricComposeRule()
    private var vrStarts = 0
    private val connected = GlassesState(present = true, model = "VITURE Pro XR", controllable = true, connected = true,
        displayId = 2, width = 1920, height = 1080, hz = 60f)

    @After fun unplug() { headset(GlassesState()) }

    @Test fun androidXrCanPlayWithoutConnectedGlasses() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        org.robolectric.Shadows.shadowOf(context.packageManager)
            .setSystemFeature("android.software.xr.api.openxr", true)
        headset(GlassesState())
        show()
        compose.onNodeWithTag("play-steamvr").assertIsEnabled().performClick()
        assertEquals(1, vrStarts)
        compose.onNodeWithTag("drop-open").performClick()
        settle()
        compose.onNodeWithTag("drop-close").assertExists()
    }

    @Test fun nothingShowsUntilAHeadsetIsConnected() {
        show()
        for (state in listOf(GlassesState(), GlassesState(present = true, displayId = 2, width = 1920, height = 1080),
            connected.copy(connected = false, permission = Glasses.Permission.ASKING))) {
            headset(state)
            settle()
            compose.onAllNodesWithTag("play-steamvr").assertCountEquals(0)
            compose.onAllNodesWithTag("drop-open").assertCountEquals(0)
        }
        compose.onAllNodesWithTag("glasses-open").assertCountEquals(0)
    }

    @Test fun aConnectedHeadsetGetsPlaySteamVrWithItsSettingsBadge() {
        headset(connected)
        show()
        compose.onAllNodesWithTag("glasses-open").assertCountEquals(0)
        compose.onNodeWithTag("play-steamvr").assertIsEnabled().performClick()
        assertEquals(1, vrStarts)
        compose.onAllNodesWithText("VITURE PRO XR").assertCountEquals(0)
        compose.onNodeWithTag("drop-open").performClick()
        settle()
        compose.onNodeWithTag("drop-close").assertExists()
        compose.onAllNodesWithText("VITURE PRO XR").assertCountEquals(1)
        compose.onNodeWithTag("drop-close").performClick()
        settle()
        compose.onAllNodesWithTag("drop-close").assertCountEquals(0)
    }

    @Test fun unpluggingClosesTheSheetAndHidesTheButton() {
        headset(connected)
        show()
        compose.onNodeWithTag("drop-open").performClick()
        settle()
        headset(GlassesState())
        settle()
        compose.onAllNodesWithTag("drop-close").assertCountEquals(0)
        compose.onAllNodesWithTag("play-steamvr").assertCountEquals(0)
    }

    @Test fun aMomentWithoutAPictureOnlyPausesPlaySteamVr() {
        headset(connected.copy(displayId = android.view.Display.INVALID_DISPLAY))
        show()
        compose.onNodeWithTag("play-steamvr").assertIsNotEnabled()
        compose.onNodeWithTag("drop-open").assertExists()
    }

    @Test fun signedInPlayerCanLaunchSteamWithoutTheIntegrationPrompt() {
        show(offlineAccount = "")
        compose.onNodeWithTag("play-steam").assertIsEnabled()
        compose.onAllNodesWithTag("integration-suggestion").assertCountEquals(0)
    }

    @Test fun dpadMovesFromHibernatedThawToPlaySteamBeforeOpeningSheet() {
        val auto = FrozenEntry("slot-auto", "Sonic Mania", 1_700_000_000_000L, 1_000_000_000L, null, auto = true)
        show(frozenSessions = listOf(auto))
        compose.onNodeWithTag("thaw-hibernated").requestFocus()
        settle()
        compose.onNodeWithTag("thaw-hibernated").assertIsFocused()
        compose.onNodeWithTag("thaw-hibernated").performKeyPress(pad(android.view.KeyEvent.KEYCODE_DPAD_DOWN))
        settle()
        compose.onNodeWithTag("play-steam").assertIsFocused()
        compose.onAllNodesWithTag("sheet-close").assertCountEquals(0)
        compose.onNodeWithTag("play-steam").performKeyPress(pad(android.view.KeyEvent.KEYCODE_DPAD_UP))
        settle()
        compose.onNodeWithTag("thaw-hibernated").assertIsFocused()
        compose.onNodeWithTag("thaw-hibernated").performKeyPress(pad(android.view.KeyEvent.KEYCODE_DPAD_DOWN))
        settle()
        compose.onNodeWithTag("play-steam").assertIsFocused()
        compose.onNodeWithTag("play-steam").performKeyPress(pad(android.view.KeyEvent.KEYCODE_DPAD_DOWN))
        settle()
        compose.onNodeWithTag("sheet-close").assertExists()
    }

    @Test fun dpadDownFromPlaySteamOpensSheetWhenNoAutoSaveExists() {
        show()
        compose.onNodeWithTag("play-steam").requestFocus()
        settle()
        compose.onNodeWithTag("play-steam").performKeyPress(pad(android.view.KeyEvent.KEYCODE_DPAD_DOWN))
        settle()
        compose.onNodeWithTag("sheet-close").assertExists()
    }

    private fun pad(code: Int) = androidx.compose.ui.input.key.KeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code))

    private fun headset(state: GlassesState) {
        val field = Glasses::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(Glasses) as MutableStateFlow<GlassesState>).value = state
    }

    private fun settle() = compose.mainClock.advanceTimeBy(2_000)

    private fun show(offlineAccount: String? = null, frozenSessions: List<FrozenEntry> = emptyList()) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            DroidDeckTheme {
                CompositionLocalProvider(LocalFrontFocus provides FrontFocus()) {
                    FocusGlideHost {
                        SteamHome(FrontEndState(
                            installed = "r9", ready = true, available = null, busy = false, stage = "", percent = -1,
                            desktopInstalled = true, offlineAccount = offlineAccount, frameGenLabel = "",
                            romsDir = null, logsEnabled = false, steamGames = emptyList(), emulators = emptyList(), running = null,
                            frozenSessions = frozenSessions, sessionSnapshots = frozenSessions.isNotEmpty(),
                        ), FrontEndActions(
                            onPlay = {}, onPlaySteamVr = { vrStarts++ }, onPlayDesktopUi = {}, onSteamGame = {}, onDesktop = {}, onEmulator = {},
                            onRom = {}, onResume = {}, onSteamSettings = {}, onDesktopSettings = {},
                            onInstallPackage = {}, onRemovePackage = {}, onRuntime = {}, onFrameGenPick = {},
                            onProtons = {}, onComponents = {}, onPerformance = {},
                            onRoms = {}, onFiles = {}, onLogs = {},
                            
                            onSetPhantomProcessLimit = { _, _ -> },
                        ), Modifier.fillMaxSize())
                    }
                }
            }
        }
        settle()
    }
}
