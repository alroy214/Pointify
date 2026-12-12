package com.alroy.pointify.core

/** Desktop-only bridge to the exact production parser, no alternate validator. */
fun main() {
    val raw = System.`in`.bufferedReader().readText()
    val design = DesignerCandidateParser.parse(raw) ?: return
    fun rgb(color: Int) = (color and 0xffffff).toString(16).padStart(6, '0').uppercase()
    println(
        """{"shape":"${design.shape.name}","fillRgb":"${rgb(design.fill)}","outlineRgb":"${rgb(design.outline)}","sizeDp":${design.sizeDp},"strokeDp":${design.strokeDp},"opacity":${design.opacity}}"""
    )
}
