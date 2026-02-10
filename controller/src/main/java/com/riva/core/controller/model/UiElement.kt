package com.riva.core.controller.model

data class UiElement(
    val index: Int,
    val bounds: Bounds,
    val text: String,
    val className: String,
    val resourceId: String,
    val type: ElementType,
    val isClickable: Boolean,
    val isCheckable: Boolean,
    val isChecked: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
    val isEnabled: Boolean,
    val isFocused: Boolean,
    val isSelected: Boolean,
    val contentDescription: String,
    val hintText: String,
    val children: List<UiElement>,
)
