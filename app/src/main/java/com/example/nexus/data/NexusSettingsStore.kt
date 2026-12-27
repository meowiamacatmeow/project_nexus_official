package com.example.nexus.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.nexusDataStore: DataStore<Preferences> by preferencesDataStore(name = "nexus_settings")

enum class AiProviderType(val displayName: String, val isLocal: Boolean) {
    LOCAL_LLAMA_CPP("Local llama.cpp", true),
    OPENROUTER_CLOUD("OpenRouter Cloud", false),
    GEMINI_CLOUD("Gemini (Optional)", false)
}

data class NexusSettings(
    val darkTheme: Boolean = true,
    val providerType: AiProviderType = AiProviderType.OPENROUTER_CLOUD,
    val lastOnlineProvider: AiProviderType = AiProviderType.OPENROUTER_CLOUD,
    val providerExplicitlySet: Boolean = false,
    val geminiModel: String = "gemini-4-hydrogen",
    val openRouterModel: String = "qwen/qwen-2.5-7b-instruct",
    val localLlamaUrl: String = "http://127.0.0.1:8080",
    val localLlamaModel: String = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
    val systemPrompt: String = "You are NEXUS, a concise, accurate, local-first personal AI agent running on Android.",
    val temperature: Float = 0.4f,
    val maxTokens: Int = 1024,
    val injectMemoryContext: Boolean = true,
    val permissionPoliciesRaw: String = "",
    val androidSafTreeUri: String = "",
    val onboardingCompleted: Boolean = false,
    val onboardingCurrentStep: Int = 0,
    val onboardingSkippedStepsRaw: String = "",
    val allowedAppPackagesRaw: String = "",
    val shellBackend: String = "KOTLIN_SANDBOX",
    val sharedWorkspacePath: String = ""
)

class NexusSettingsStore(private val context: Context) {
    private object Keys {
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val PROVIDER_TYPE = stringPreferencesKey("provider_type")
        val LAST_ONLINE_PROVIDER = stringPreferencesKey("last_online_provider")
        val PROVIDER_EXPLICIT = booleanPreferencesKey("provider_explicit")
        val GEMINI_MODEL = stringPreferencesKey("gemini_model")
        val OPENROUTER_MODEL = stringPreferencesKey("openrouter_model")
        val LOCAL_LLAMA_URL = stringPreferencesKey("local_llama_url")
        val LOCAL_LLAMA_MODEL = stringPreferencesKey("local_llama_model")
        val SYSTEM_PROMPT = stringPreferencesKey("system_prompt")
        val TEMPERATURE = floatPreferencesKey("temperature")
        val MAX_TOKENS = intPreferencesKey("max_tokens")
        val INJECT_MEMORY = booleanPreferencesKey("inject_memory")
        val PERMISSION_POLICIES = stringPreferencesKey("permission_policies")
        val ANDROID_SAF_TREE_URI = stringPreferencesKey("android_saf_tree_uri")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val ONBOARDING_CURRENT_STEP = intPreferencesKey("onboarding_current_step")
        val ONBOARDING_SKIPPED_STEPS = stringPreferencesKey("onboarding_skipped_steps")
        val ALLOWED_APP_PACKAGES = stringPreferencesKey("allowed_app_packages")
        val SHELL_BACKEND = stringPreferencesKey("shell_backend")
        val SHARED_WORKSPACE_PATH = stringPreferencesKey("shared_workspace_path")
    }

    val settingsFlow: Flow<NexusSettings> = context.nexusDataStore.data.map { prefs ->
        val savedProvider = prefs[Keys.PROVIDER_TYPE]?.let {
            runCatching { AiProviderType.valueOf(it) }.getOrNull()
        }
        val explicit = prefs[Keys.PROVIDER_EXPLICIT] ?: (savedProvider != null)
        val provider = savedProvider ?: AiProviderType.OPENROUTER_CLOUD
        val lastOnline = prefs[Keys.LAST_ONLINE_PROVIDER]?.let {
            runCatching { AiProviderType.valueOf(it) }.getOrNull()?.takeIf { p -> !p.isLocal }
        } ?: if (!provider.isLocal) provider else AiProviderType.OPENROUTER_CLOUD

        NexusSettings(
            darkTheme = prefs[Keys.DARK_THEME] ?: true,
            providerType = provider,
            lastOnlineProvider = lastOnline,
            providerExplicitlySet = explicit,
            geminiModel = prefs[Keys.GEMINI_MODEL] ?: "gemini-4-hydrogen",
            openRouterModel = prefs[Keys.OPENROUTER_MODEL] ?: "qwen/qwen-2.5-7b-instruct",
            localLlamaUrl = prefs[Keys.LOCAL_LLAMA_URL] ?: "http://127.0.0.1:8080",
            localLlamaModel = prefs[Keys.LOCAL_LLAMA_MODEL] ?: "qwen2.5-0.5b-instruct-q4_k_m.gguf",
            systemPrompt = prefs[Keys.SYSTEM_PROMPT]
                ?: "You are NEXUS, a concise, accurate, local-first personal AI agent running on Android.",
            temperature = prefs[Keys.TEMPERATURE] ?: 0.4f,
            maxTokens = prefs[Keys.MAX_TOKENS] ?: 1024,
            injectMemoryContext = prefs[Keys.INJECT_MEMORY] ?: true,
            permissionPoliciesRaw = prefs[Keys.PERMISSION_POLICIES] ?: "",
            androidSafTreeUri = prefs[Keys.ANDROID_SAF_TREE_URI] ?: "",
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            onboardingCurrentStep = prefs[Keys.ONBOARDING_CURRENT_STEP] ?: 0,
            onboardingSkippedStepsRaw = prefs[Keys.ONBOARDING_SKIPPED_STEPS] ?: "",
            allowedAppPackagesRaw = prefs[Keys.ALLOWED_APP_PACKAGES] ?: "",
            shellBackend = prefs[Keys.SHELL_BACKEND] ?: "KOTLIN_SANDBOX",
            sharedWorkspacePath = prefs[Keys.SHARED_WORKSPACE_PATH] ?: ""
        )
    }

    suspend fun updateDarkTheme(dark: Boolean) {
        context.nexusDataStore.edit { it[Keys.DARK_THEME] = dark }
    }

    suspend fun updateProvider(provider: AiProviderType, explicit: Boolean = true) {
        context.nexusDataStore.edit {
            it[Keys.PROVIDER_TYPE] = provider.name
            if (explicit) {
                it[Keys.PROVIDER_EXPLICIT] = true
            }
            if (!provider.isLocal) {
                it[Keys.LAST_ONLINE_PROVIDER] = provider.name
            }
        }
    }

    suspend fun updateInferenceConfig(
        geminiModel: String,
        openRouterModel: String,
        localLlamaUrl: String,
        localLlamaModel: String,
        systemPrompt: String,
        temperature: Float,
        maxTokens: Int,
        injectMemory: Boolean
    ) {
        context.nexusDataStore.edit {
            it[Keys.GEMINI_MODEL] = geminiModel
            it[Keys.OPENROUTER_MODEL] = openRouterModel
            it[Keys.LOCAL_LLAMA_URL] = localLlamaUrl.trimEnd('/')
            it[Keys.LOCAL_LLAMA_MODEL] = localLlamaModel
            it[Keys.SYSTEM_PROMPT] = systemPrompt
            it[Keys.TEMPERATURE] = temperature.coerceIn(0f, 1.5f)
            it[Keys.MAX_TOKENS] = maxTokens.coerceIn(128, 4096)
            it[Keys.INJECT_MEMORY] = injectMemory
        }
    }

    suspend fun updatePermissionPoliciesRaw(raw: String) {
        context.nexusDataStore.edit { it[Keys.PERMISSION_POLICIES] = raw }
    }

    suspend fun updateSafTreeUri(uri: String) {
        context.nexusDataStore.edit { it[Keys.ANDROID_SAF_TREE_URI] = uri }
    }

    suspend fun updateOnboardingState(
        completed: Boolean,
        currentStep: Int,
        skippedStepsRaw: String
    ) {
        context.nexusDataStore.edit {
            it[Keys.ONBOARDING_COMPLETED] = completed
            it[Keys.ONBOARDING_CURRENT_STEP] = currentStep
            it[Keys.ONBOARDING_SKIPPED_STEPS] = skippedStepsRaw
        }
    }

    suspend fun updateAllowedAppPackagesRaw(raw: String) {
        context.nexusDataStore.edit { it[Keys.ALLOWED_APP_PACKAGES] = raw }
    }

    suspend fun updateShellBackend(backendName: String) {
        context.nexusDataStore.edit { it[Keys.SHELL_BACKEND] = backendName }
    }

    suspend fun updateSharedWorkspacePath(path: String) {
        context.nexusDataStore.edit { it[Keys.SHARED_WORKSPACE_PATH] = path }
    }

    suspend fun updateLocalModelSelection(modelFilename: String, switchToLocalProvider: Boolean) {
        context.nexusDataStore.edit {
            it[Keys.LOCAL_LLAMA_MODEL] = modelFilename
            if (switchToLocalProvider) {
                it[Keys.PROVIDER_TYPE] = AiProviderType.LOCAL_LLAMA_CPP.name
                it[Keys.PROVIDER_EXPLICIT] = true
            }
        }
    }

    companion object {
        /**
         * Offline-first default provider selection:
         * - When the user has not explicitly picked a provider, choose LOCAL_LLAMA_CPP if at least
         *   one local GGUF model is installed/registered on disk, otherwise OPENROUTER_CLOUD.
         * - Gemini remains an optional extra selected explicitly by the user.
         */
        fun resolveDefaultProvider(
            hasRegisteredLocalModel: Boolean,
            hasExplicitChoice: Boolean,
            savedProvider: AiProviderType
        ): AiProviderType {
            if (hasExplicitChoice) return savedProvider
            return if (hasRegisteredLocalModel) AiProviderType.LOCAL_LLAMA_CPP else AiProviderType.OPENROUTER_CLOUD
        }

        fun toggleOnlineOfflineTarget(current: NexusSettings): AiProviderType {
            return if (current.providerType.isLocal) {
                current.lastOnlineProvider.takeIf { !it.isLocal } ?: AiProviderType.OPENROUTER_CLOUD
            } else {
                AiProviderType.LOCAL_LLAMA_CPP
            }
        }
    }
}
