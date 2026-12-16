package com.alroy.pointify.engine

import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerRenderer

internal fun exactDisplayScaleOverride(
    fingerprint: String?,
    overrides: Map<String, Float>
): Float? = fingerprint?.let(overrides::get)

internal fun displayPointerFactor(
    design: PointerDesign,
    external: Boolean,
    scaleOverride: Float?
): Float = scaleOverride ?: if (external) design.externalScale else design.defaultScale

internal fun displayPointerDensity(
    design: PointerDesign,
    logicalDensity: Float,
    external: Boolean,
    scaleOverride: Float?
): Float = PointerRenderer.effectiveDensity(
    logicalDensity,
    true,
    displayPointerFactor(design, external, scaleOverride)
)
