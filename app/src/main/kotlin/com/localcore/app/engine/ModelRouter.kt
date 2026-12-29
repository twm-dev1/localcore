package com.localcore.app.engine

import com.localcore.app.models.InstalledModel
import com.localcore.app.models.ModelRole

/**
 * Pure capability-aware model router (unit-testable on JVM).
 *
 * - For text tasks, uses the user's selected default LLM.
 * - For vision tasks, automatically pairs the active Vision projector (mmproj) with a compatible
 *   installed LLM (even if the user's default text LLM is a faster text-only model like Gemma 3n or Qwen3).
 */
object ModelRouter {
    data class VisionPair(
        val llm: InstalledModel,
        val mmproj: InstalledModel,
    )

    fun resolveVisionPair(
        installed: List<InstalledModel>,
        defaultLlm: InstalledModel?,
        defaultMmproj: InstalledModel?,
    ): VisionPair? {
        val mmproj = defaultMmproj ?: installed.firstOrNull { it.role == ModelRole.VISION_MMPROJ } ?: return null
        val requiredPrefix = mmproj.pairedLlmId

        // Prefer the user's default LLM if compatible
        if (defaultLlm != null && isCompatible(defaultLlm, requiredPrefix)) {
            return VisionPair(defaultLlm, mmproj)
        }

        // Otherwise automatically route to any installed compatible LLM
        val compatible = installed.firstOrNull { it.role == ModelRole.LLM && isCompatible(it, requiredPrefix) }
            ?: return null
        return VisionPair(compatible, mmproj)
    }

    fun isCompatible(llm: InstalledModel, pairedLlmPrefix: String?): Boolean {
        if (pairedLlmPrefix.isNullOrBlank()) return true
        return llm.id.startsWith(pairedLlmPrefix, ignoreCase = true)
    }
}
