package com.gomezmart.app.dialog

import com.gomezmart.app.data.ProductEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class ProductQuickViewSheetTest {

    @Test
    fun parseCodes_separaLimpiaYQuitaDuplicados() {
        assertEquals(listOf("775123", "ABC-1"), ProductQuickViewSheet.parseCodes(" 775123 , ,ABC-1,775123"))
        assertEquals(emptyList<String>(), ProductQuickViewSheet.parseCodes(null))
        assertEquals(emptyList<String>(), ProductQuickViewSheet.parseCodes(" , "))
    }

    @Test
    fun codeContent_usaPrimerCodigoONombre() {
        assertEquals("775123", ProductQuickViewSheet.codeContent(ProductEntity(codigo = "775123,999", nombre = "Adrenaline")))
        assertEquals("Adrenaline", ProductQuickViewSheet.codeContent(ProductEntity(codigo = "", nombre = " Adrenaline ")))
        val sinNada = ProductEntity(codigo = "", nombre = "")
        assertEquals(sinNada.id, ProductQuickViewSheet.codeContent(sinNada))
    }
}
