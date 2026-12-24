package com.alvaro.musicly.ui.common

/**
 * Cálculo puro del padding que deben sumar las barras del sistema y/o el
 * teclado al padding original de la vista raíz. Se separa de Android para
 * poder probarlo con JUnit sin emulador.
 */
data class InsetsPadding(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    /**
     * Suma los insets al padding inicial.
     *
     * `bottom` usa el máximo entre barras del sistema y teclado (`imeBottom`)
     * para que el IME empuje el contenido sin duplicar la altura de la barra
     * de navegación. `maxOf` protege también contra valores negativos.
     */
    fun applyTo(
        initialLeft: Int,
        initialTop: Int,
        initialRight: Int,
        initialBottom: Int,
    ): InsetsPadding = InsetsPadding(
        left = initialLeft + maxOf(0, left),
        top = initialTop + maxOf(0, top),
        right = initialRight + maxOf(0, right),
        bottom = initialBottom + maxOf(0, bottom),
    )

    companion object {
        /** Combina barras/cutout con el IME: abajo gana el mayor de ambos. */
        fun from(
            barsLeft: Int,
            barsTop: Int,
            barsRight: Int,
            barsBottom: Int,
            imeBottom: Int,
        ): InsetsPadding = InsetsPadding(
            left = maxOf(0, barsLeft),
            top = maxOf(0, barsTop),
            right = maxOf(0, barsRight),
            bottom = maxOf(0, maxOf(barsBottom, imeBottom)),
        )
    }
}
