package com.arcana.brain.app

import com.arcana.brain.app.screens.treeLabel
import kotlin.test.Test
import kotlin.test.assertEquals

/** A run of a sequence is told apart by its suite, so the suite leads the row and the model is what gets cut. */
class RunTreeLabelTest {
    @Test fun theSuiteComesFirstAndTheModelFollows() {
        assertEquals("conversation  qwen4:35b-a3b-iq3_xxs · default (model decides)", treeLabel("qwen4:35b-a3b-iq3_xxs · default (model decides) › conversation", 12))
        assertEquals("basic         m · off", treeLabel("m · off › basic", 12), "short suites are padded so the models line up")
    }
    @Test fun aLabelWithoutASuiteIsShownAsItIs() {
        assertEquals("qwen3:8b · off", treeLabel("qwen3:8b · off", 12))
    }
    @Test fun searchOnlyAlsoLeadsWithItsSuite() {
        assertEquals("retrieval     search only", treeLabel("search only › retrieval", 12))
    }
}
