package com.droiddeck.launcher.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SplitPrimaryButtonTest {
    @get:Rule val compose = createRobolectricComposeRule()

    @Test fun theLabelOpensAndTheArrowOpensTheMenu() {
        var opened = 0
        var menus = 0
        compose.setContent {
            DroidDeckTheme {
                SplitPrimaryButton("Open", menuDescription = "Start options", onMenu = { menus++ }) { opened++ }
            }
        }
        compose.onNodeWithText("Open").performClick()
        compose.runOnIdle { assertEquals(1 to 0, opened to menus) }
        compose.onNodeWithContentDescription("Start options").performClick()
        compose.runOnIdle { assertEquals(1 to 1, opened to menus) }
    }

    @Test fun eachPartTakesTheFocusOnItsOwnWithoutAColourOverTheLabel() {
        lateinit var glide: FocusGlide
        compose.setContent {
            val view = LocalView.current
            glide = remember(view) { FocusGlide(view) }
            DroidDeckTheme(Themes.ELECTRIC) {
                CompositionLocalProvider(LocalFocusGlide provides glide) {
                    SplitPrimaryButton("Open", menuDescription = "Start options", onMenu = {}) {}
                }
            }
        }
        val label = compose.onNodeWithText("Open")
        val arrow = compose.onNodeWithContentDescription("Start options")
        label.performSemanticsAction(SemanticsActions.RequestFocus)
        label.assertIsFocused()
        compose.runOnIdle {
            assertNotNull(glide.current)
            assertEquals(0f, glide.current!!.fillAlpha)
        }
        arrow.performSemanticsAction(SemanticsActions.RequestFocus)
        arrow.assertIsFocused()
        label.assertIsNotFocused()
        compose.runOnIdle { assertEquals(0f, glide.current!!.fillAlpha) }
    }

    @Test fun aDisabledLabelLeavesTheArrowWorking() {
        var opened = 0
        var menus = 0
        compose.setContent {
            DroidDeckTheme {
                SplitPrimaryButton("Open", menuDescription = "Start options", onMenu = { menus++ }, enabled = false) { opened++ }
            }
        }
        compose.onNodeWithText("Open").performClick()
        compose.onNodeWithContentDescription("Start options").performClick()
        compose.runOnIdle { assertEquals(0 to 1, opened to menus) }
    }
}
