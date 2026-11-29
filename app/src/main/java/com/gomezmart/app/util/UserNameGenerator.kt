package com.gomezmart.app.util

import android.content.Context
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await
import java.util.Random

object UserNameGenerator {

    fun generateRandomUsername(): String {
        val randomNum = Random().nextInt(900000) + 100000
        return "user$randomNum"
    }

    suspend fun generateUniqueUsername(): String {
        val firestore = try { FirebaseFirestore.getInstance() } catch (_: Exception) { null }
        var candidate = generateRandomUsername()
        if (firestore == null) return candidate

        var isUnique = false
        var attempts = 0

        while (!isUnique && attempts < 10) {
            attempts++
            try {
                val query = firestore.collection("users")
                    .whereEqualTo("name", candidate)
                    .limit(1)
                    .get()
                    .await()

                if (query.isEmpty) {
                    isUnique = true
                } else {
                    candidate = generateRandomUsername()
                }
            } catch (_: Exception) {
                isUnique = true
            }
        }
        return candidate
    }

    fun getOrGenerateName(context: Context, nameCandidate: String?, uid: String? = null): String {
        if (!nameCandidate.isNullOrBlank() && 
            !nameCandidate.equals("Usuario Gomezmart", ignoreCase = true) && 
            !nameCandidate.equals("Usuario GoMezMart", ignoreCase = true) && 
            !nameCandidate.equals("Usuario", ignoreCase = true)
        ) {
            return nameCandidate
        }

        val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val savedName = prefs.getString("user_full_name", null)
        if (!savedName.isNullOrBlank() && 
            !savedName.equals("Usuario Gomezmart", ignoreCase = true) && 
            !savedName.equals("Usuario GoMezMart", ignoreCase = true) && 
            !savedName.equals("Usuario", ignoreCase = true)
        ) {
            return savedName
        }

        val generated = if (!uid.isNullOrEmpty()) {
            val num = (Math.abs(uid.hashCode()) % 900000) + 100000
            "user$num"
        } else {
            generateRandomUsername()
        }

        prefs.edit().putString("user_full_name", generated).apply()
        return generated
    }
}
