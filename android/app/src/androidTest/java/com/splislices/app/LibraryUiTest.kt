package com.splislices.app

import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import org.junit.Rule
import org.junit.Test

class LibraryUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun demoQueueCanBeSearchedAndAddSheetOpens() {
        compose.onAllNodesWithText("Library")[0].performTouchInput { longClick() }
        compose.onNodeWithText("PROCESSING QUEUE (5)").assertIsDisplayed()
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Hysteria")
        compose.onNodeWithText("PROCESSING QUEUE (1)").assertIsDisplayed()
        compose.onNodeWithText("Hysteria").assertIsDisplayed()
        compose.onNodeWithContentDescription("Add song").performClick()
        compose.onNodeWithText("Choose file").assertIsDisplayed()
    }
}
