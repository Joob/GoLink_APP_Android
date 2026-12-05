package co.golink.tester.di

import co.golink.tester.BuildConfig
import co.golink.tester.data.config.BackendUrlHolder
import co.golink.tester.network.interceptors.AppLoggerInterceptor
import co.golink.tester.network.interceptors.AuthInterceptor
import co.golink.tester.network.interceptors.HostRewriteInterceptor
import co.golink.tester.network.interceptors.SessionGuardInterceptor
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
    }

    @Provides
    @Singleton
    @Named("base")
    fun provideBaseOkHttp(backendUrl: BackendUrlHolder): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            // Identifica a app: o servidor isenta-a do Cloudflare Turnstile (só existe na web).
            // Só para o backend (não para URLs assinados de S3/CDN nem terceiros). Network
            // interceptor: já vê o host final (depois do HostRewrite e de cada redirect).
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                val backendHost = backendUrl.current.toHttpUrlOrNull()?.host
                chain.proceed(
                    if (request.url.host == backendHost) {
                        request.newBuilder().header("X-GoLink-Client", "android/${BuildConfig.VERSION_NAME}").build()
                    } else request
                )
            }
        if (BuildConfig.DEBUG) {
            // HEADERS instead of BODY: BODY buffers the entire request/response body
            // in memory for inspection, which causes OOM and timeouts on large uploads.
            builder.addInterceptor(
                HttpLoggingInterceptor().apply {
                    level = HttpLoggingInterceptor.Level.HEADERS
                    redactHeader("Authorization")
                    redactHeader("Cookie")
                    redactHeader("Set-Cookie")
                }
            )
        }
        return builder.build()
    }

    @Provides
    @Singleton
    @Named("authed")
    fun provideAuthedOkHttp(
        @Named("base") base: OkHttpClient,
        hostRewrite: HostRewriteInterceptor,
        auth: AuthInterceptor,
        sessionGuard: SessionGuardInterceptor,
        e2eSetup: co.golink.tester.network.interceptors.E2ESetupInterceptor,
        appLogger: AppLoggerInterceptor,
    ): OkHttpClient = base.newBuilder()
        .addInterceptor(hostRewrite)
        .addInterceptor(auth)
        .addInterceptor(sessionGuard)
        .addInterceptor(e2eSetup)
        .addInterceptor(appLogger)
        .build()

    @Provides
    @Singleton
    fun provideRetrofit(
        @Named("authed") client: OkHttpClient,
        json: Json,
    ): Retrofit = Retrofit.Builder()
        .baseUrl("http://localhost/")
        .client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()

    @Provides
    @Singleton
    @Named("longRunning")
    fun provideLongRunningOkHttp(
        @Named("authed") authed: OkHttpClient,
    ): OkHttpClient = authed.newBuilder()
        .readTimeout(5, TimeUnit.MINUTES)
        .writeTimeout(5, TimeUnit.MINUTES)
        .callTimeout(10, TimeUnit.MINUTES)
        .build()

    // Downloads de ficheiros: SEM callTimeout — o do "longRunning" (10 min)
    // abrangia a leitura do corpo inteiro e cortava qualquer download de vários
    // GB. Fica só o timeout por leitura (ligação parada), e quem lê retoma com
    // Range (ResumableHttpInputStream).
    @Provides
    @Singleton
    @Named("download")
    fun provideDownloadOkHttp(
        @Named("authed") authed: OkHttpClient,
    ): OkHttpClient = authed.newBuilder()
        .readTimeout(2, TimeUnit.MINUTES)
        .writeTimeout(2, TimeUnit.MINUTES)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(true)
        .build()

    @Provides
    @Singleton
    @Named("longRunningRetrofit")
    fun provideLongRunningRetrofit(
        @Named("longRunning") client: OkHttpClient,
        json: Json,
    ): Retrofit = Retrofit.Builder()
        .baseUrl("http://localhost/")
        .client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()
}
