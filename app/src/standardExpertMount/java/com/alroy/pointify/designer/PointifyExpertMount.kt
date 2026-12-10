package com.alroy.pointify.designer

import androidx.compose.runtime.Composable

internal const val POINTIFY_EXPERT_LAB = false

@Composable
internal fun PointifyExpertMount(content: @Composable () -> Unit) = content()
