package com.controleremulator.layout

/** The naming rules of the editor's Layouts menu, kept free of views so they can be tested. */
object LayoutNaming {

    /** The name offered when saving [currentName] as a new layout. */
    fun defaultCopyName(currentName: String): String = "${currentName.trim()} copy"

    /** The name the user typed, trimmed, or null when it is blank and must be refused. */
    fun cleanName(raw: CharSequence?): String? = raw?.toString()?.trim()?.takeIf { it.isNotEmpty() }

    /** The layout to make active after [deletedId] is deleted: Modern if it was the active one, else unchanged. */
    fun activeIdAfterDelete(deletedId: String, activeId: String?): String =
        if (activeId == null || activeId == deletedId) LayoutPresets.MODERN_ID else activeId
}
