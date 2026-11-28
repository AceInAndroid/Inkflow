package com.aceinandroid.inkflow.ui.ai

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.aceinandroid.inkflow.core.ai.BookMaterial

/** One composition scope's accepted repository projection. Accessed on the UI dispatcher.
 * This sequences local loads; it grants no source or model authorization.
 */
internal class BookHubProjectionState {
    data class Data(val boundary: Double, val materials: List<BookMaterial>)

    var data by mutableStateOf<Data?>(null)
        private set
    private var version = 0L

    fun beginRefresh(): Long = ++version
    fun accepts(request: Long): Boolean = request == version

    fun publish(request: Long, projection: Data): Boolean {
        if (!accepts(request)) return false
        data = projection.copy(materials = projection.materials.toList())
        return true
    }

    fun material(id: String?): BookMaterial? = id?.let { selected ->
        data?.materials?.firstOrNull { it.id == selected }
    }
}
