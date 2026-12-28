package com.acd212.musicly.ui.youtube

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.acd212.musicly.R
import com.acd212.musicly.databinding.ItemSearchHistoryBinding
import com.acd212.musicly.databinding.PopupSearchHistoryBinding

/**
 * Ventana emergente con las búsquedas recientes sobre el buscador de YouTube
 * Music. Se ancla a la vista indicada (el contenedor de búsqueda), ocupa su
 * ancho y acota la altura de la lista: si hay más sugerencias, la lista hace
 * scroll y el botón de borrado queda siempre visible.
 *
 * No conoce el almacén del historial: la actividad pasa la lista ya filtrada
 * con [show] y [update] y reacciona a los callbacks. No es enfocable (no roba
 * foco ni teclado al campo de búsqueda, para poder seguir escribiendo y
 * filtrando las sugerencias) y se cierra al tocar fuera gracias al fondo
 * transparente.
 */
class SearchHistoryPopup(
    private val anchor: View,
    private val onSelect: (String) -> Unit,
    private val onRemove: (String) -> Unit,
    private val onClear: () -> Unit,
) {

    private val context: Context = anchor.context
    private val binding = PopupSearchHistoryBinding.inflate(LayoutInflater.from(context))
    private val adapter = HistoryAdapter()

    private val popupWindow: PopupWindow

    val isShowing: Boolean get() = popupWindow.isShowing

    init {
        binding.historyList.layoutManager = LinearLayoutManager(context)
        binding.historyList.adapter = adapter
        binding.clearHistory.setOnClickListener { onClear() }

        popupWindow = PopupWindow(
            binding.root,
            resolveWidth(),
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        // Sin foco: el campo de búsqueda conserva el foco y el teclado, de modo
        // que se puede seguir escribiendo para filtrar mientras el popup está
        // visible. Se cierra al tocar fuera (fondo transparente + dispatchTouchEvent
        // de la actividad) o al pulsar una sugerencia.
        popupWindow.isFocusable = false
        popupWindow.isOutsideTouchable = true
        // Un fondo (aunque sea transparente) es lo que permite cerrar al
        // tocar fuera de la ventana.
        popupWindow.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popupWindow.inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        popupWindow.elevation = dp(8).toFloat()
    }

    /** Muestra las sugerencias; con la lista vacía no muestra nada. */
    fun show(suggestions: List<String>) {
        submit(suggestions)
        if (suggestions.isEmpty()) {
            dismiss()
            return
        }
        if (!popupWindow.isShowing && anchor.isAttachedToWindow) {
            popupWindow.width = resolveWidth()
            popupWindow.height = ViewGroup.LayoutParams.WRAP_CONTENT
            popupWindow.showAsDropDown(anchor, 0, dp(4))
        }
    }

    /**
     * Actualiza las sugerencias ya visible (o las muestra si aún no lo está);
     * si la lista queda vacía, la ventana se cierra.
     */
    fun update(suggestions: List<String>) {
        if (suggestions.isEmpty()) {
            submit(suggestions)
            dismiss()
        } else if (popupWindow.isShowing) {
            submit(suggestions)
        } else {
            show(suggestions)
        }
    }

    fun dismiss() {
        if (popupWindow.isShowing) popupWindow.dismiss()
    }

    private fun submit(suggestions: List<String>) {
        adapter.submit(suggestions)
        binding.clearHistory.visibility =
            if (suggestions.isEmpty()) View.GONE else View.VISIBLE
        resizeList(suggestions.size)
    }

    /** Altura acotada: como mucho [MAX_LIST_HEIGHT_DP] de lista (con scroll). */
    private fun resizeList(count: Int) {
        val listHeight = (count * dp(ITEM_HEIGHT_DP)).coerceAtMost(dp(MAX_LIST_HEIGHT_DP))
        val params = (binding.historyList.layoutParams as? LinearLayout.LayoutParams)
            ?: LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        params.height = listHeight
        binding.historyList.layoutParams = params
    }

    private fun resolveWidth(): Int =
        anchor.width.takeIf { it > 0 } ?: ViewGroup.LayoutParams.MATCH_PARENT

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    private inner class HistoryAdapter : RecyclerView.Adapter<HistoryAdapter.Holder>() {

        private var items: List<String> = emptyList()

        fun submit(newItems: List<String>) {
            val oldItems = items
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = oldItems.size

                override fun getNewListSize(): Int = newItems.size

                override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                    oldItems[oldItemPosition] == newItems[newItemPosition]

                override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                    oldItems[oldItemPosition] == newItems[newItemPosition]
            })
            items = newItems
            diff.dispatchUpdatesTo(this)
        }

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(
                ItemSearchHistoryBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false,
                ),
            )

        override fun onBindViewHolder(holder: Holder, position: Int) =
            holder.bind(items[position])

        inner class Holder(private val binding: ItemSearchHistoryBinding) :
            RecyclerView.ViewHolder(binding.root) {

            fun bind(query: String) {
                binding.historyText.text = query
                binding.removeHistory.contentDescription = binding.root.context.getString(
                    R.string.ytmusic_search_history_remove_item,
                    query,
                )
                binding.historyRow.setOnClickListener { onSelect(query) }
                binding.removeHistory.setOnClickListener { onRemove(query) }
            }
        }
    }

    private companion object {
        const val ITEM_HEIGHT_DP = 56
        const val MAX_LIST_HEIGHT_DP = 264
    }
}
