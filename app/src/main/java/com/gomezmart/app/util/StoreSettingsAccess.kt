package com.gomezmart.app.util

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query

/**
 * Lecturas de las páginas de negocio (`users/{uid}/settings`) hechas por quien NO es el dueño.
 *
 * Las reglas de Firestore solo dejan ver a terceros las páginas publicadas (`is_online == true`);
 * los borradores son del dueño y sus colaboradores. Una consulta sin ese filtro la rechaza el
 * servidor entera, aunque todas las páginas estén publicadas, así que toda lectura de páginas
 * ajenas debe pasar por aquí.
 */
object StoreSettingsAccess {
    const val PUBLISHED_FIELD = "is_online"

    /**
     * Páginas de [ownerUid] que el usuario actual puede ver: todas si es el dueño (o si
     * [fullAccess], cuando quien llama ya sabe que es dueño o colaborador); si no, solo las publicadas.
     */
    fun visibleSettings(db: FirebaseFirestore, ownerUid: String, fullAccess: Boolean = false): Query {
        val col = db.collection("users").document(ownerUid).collection("settings")
        val me = FirebaseAuth.getInstance().currentUser?.uid
        return if (fullAccess || (me != null && me == ownerUid)) col else col.whereEqualTo(PUBLISHED_FIELD, true)
    }

    /** Páginas publicadas de todos los negocios (Mercado, buscador, recomendaciones). */
    fun publishedSettingsGroup(db: FirebaseFirestore): Query =
        db.collectionGroup("settings").whereEqualTo(PUBLISHED_FIELD, true)
}
