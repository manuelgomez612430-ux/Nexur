package com.gomezmart.app.network

import com.google.gson.annotations.SerializedName
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Path
import retrofit2.http.Query

// Modelos de Respuesta compatibles con apisperu.com
data class DniResponse(
    val success: Boolean,
    val data: DniData?
)

data class DniData(
    @SerializedName("numero") val numero: String?,
    @SerializedName("nombre") val nombre: String?,
    @SerializedName("nombres") val nombres: String?,
    @SerializedName("apellidoPaterno") val apellidoPaterno: String?,
    @SerializedName("apellidoMaterno") val apellidoMaterno: String?,
    @SerializedName("nombre_completo") val nombre_completo: String?,
    @SerializedName("nombreCompleto") val nombreCompleto: String?
)

data class RucResponse(
    val success: Boolean,
    val data: RucData?
)

data class RucData(
    @SerializedName("numero") val numero: String?,
    @SerializedName("razonSocial") val razonSocial: String?,
    @SerializedName("razon_social") val razon_social: String?,
    @SerializedName("nombre_o_razon_social") val nombre_o_razon_social: String?,
    @SerializedName("direccion") val direccion: String?,
    @SerializedName("direccion_completa") val direccion_completa: String?,
    @SerializedName("estado") val estado: String?,
    @SerializedName("condicion") val condicion: String?
)

// Interfaz pública estable usada por actividades y módulos dinámicos
interface PeruConsultasApi {
    suspend fun buscarDni(dni: String, token: String): DniResponse
    suspend fun buscarRuc(ruc: String, token: String): RucResponse
}

// Interfaz interna de Retrofit: prioriza Authorization: Bearer y conserva ?token= solo como
// respaldo si un endpoint/plan de apisperu.com exige parámetro en query.
internal interface PeruConsultasApiInternal {
    @GET("dni/{dni}")
    suspend fun buscarDniBearer(
        @Path("dni") dni: String,
        @Header("Authorization") authorization: String
    ): DniResponse

    @GET("dni/{dni}")
    suspend fun buscarDniQuery(
        @Path("dni") dni: String,
        @Query("token") token: String
    ): DniResponse

    @GET("ruc/{ruc}")
    suspend fun buscarRucBearer(
        @Path("ruc") ruc: String,
        @Header("Authorization") authorization: String
    ): RucResponse

    @GET("ruc/{ruc}")
    suspend fun buscarRucQuery(
        @Path("ruc") ruc: String,
        @Query("token") token: String
    ): RucResponse
}

// Cliente Retrofit con validación estricta de DNI (8 dígitos) y RUC (11 dígitos)
object RetrofitClient {
    private const val BASE_URL = "https://dniruc.apisperu.com/api/v1/"
    private val DNI_REGEX = Regex("^\\d{8}$")
    private val RUC_REGEX = Regex("^\\d{11}$")

    private val rawApi: PeruConsultasApiInternal by lazy {
        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(PeruConsultasApiInternal::class.java)
    }

    val api: PeruConsultasApi by lazy {
        object : PeruConsultasApi {
            override suspend fun buscarDni(dni: String, token: String): DniResponse {
                val cleanDni = dni.trim()
                val cleanToken = token.trim()
                if (!DNI_REGEX.matches(cleanDni) || cleanToken.isEmpty()) {
                    return DniResponse(success = false, data = null)
                }
                return try {
                    rawApi.buscarDniBearer(cleanDni, "Bearer $cleanToken")
                } catch (e: HttpException) {
                    if (e.code() == 401 || e.code() == 403) {
                        rawApi.buscarDniQuery(cleanDni, cleanToken)
                    } else {
                        throw e
                    }
                }
            }

            override suspend fun buscarRuc(ruc: String, token: String): RucResponse {
                val cleanRuc = ruc.trim()
                val cleanToken = token.trim()
                if (!RUC_REGEX.matches(cleanRuc) || cleanToken.isEmpty()) {
                    return RucResponse(success = false, data = null)
                }
                return try {
                    rawApi.buscarRucBearer(cleanRuc, "Bearer $cleanToken")
                } catch (e: HttpException) {
                    if (e.code() == 401 || e.code() == 403) {
                        rawApi.buscarRucQuery(cleanRuc, cleanToken)
                    } else {
                        throw e
                    }
                }
            }
        }
    }
}
