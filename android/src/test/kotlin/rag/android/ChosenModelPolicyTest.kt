package rag.android

import rag.embed.OnnxModels
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** [ChosenModelPolicy] (Phase 12 step 6): the user's model everywhere, the base's limits. */
class ChosenModelPolicyTest {
    private val gemma = OnnxModels.EMBEDDINGGEMMA_INT8
    private val big = DeviceMemory(8L shl 30, lowRam = false)
    private val small = DeviceMemory(3L shl 30, lowRam = false)

    @Test
    fun `the chosen model for every tier, language and search`() {
        val p = ChosenModelPolicy(gemma)
        for (tier in DeviceTier.entries) {
            assertSame(gemma, p.model(tier))
            assertSame(gemma, p.expert("es", tier))
            assertSame(gemma, p.shared(tier))
        }
        assertEquals(listOf(gemma), ModelRoutes.indexModels(p, DeviceTier.SMALL, "es"))
        assertSame(gemma, ModelRoutes.searchModel(p, DeviceTier.LARGE, setOf("en", "es")))
        assertEquals(2, p.maxLoadedModels(big))
        assertEquals(1, p.maxLoadedModels(small))
        assertEquals(DeviceTier.SMALL, p.tier(small))
    }

    @Test
    fun `without a choice it is the base policy`() {
        val p = ChosenModelPolicy(null)
        assertSame(OnnxModels.MXBAI_EMBED_LARGE_INT8, p.model(DeviceTier.LARGE))
        assertSame(OnnxModels.NOMIC_EMBED_TEXT_INT8, p.shared(DeviceTier.SMALL))
    }
}
