package it.coscienza.core

/**
 * Configurazione ad albero JSON, con le stesse sezioni e chiavi del config.json della versione Python
 * (un config.json della versione Python si può importare: le chiavi sconosciute vengono ignorate).
 */
class AppConfig(val root: MutableMap<String, Any?>) {

    fun get(path: String): Any? {
        var cur: Any? = root
        for (part in path.split('.')) {
            val m = cur as? Map<*, *> ?: return null
            cur = m[part]
            if (cur == null) return null
        }
        return cur
    }

    @Suppress("UNCHECKED_CAST")
    fun set(path: String, value: Any?) {
        val parts = path.split('.')
        var cur: MutableMap<String, Any?> = root
        for (i in 0 until parts.size - 1) {
            val next = cur[parts[i]]
            cur = if (next is MutableMap<*, *>) next as MutableMap<String, Any?> else {
                val created = LinkedHashMap<String, Any?>()
                cur[parts[i]] = created
                created
            }
        }
        cur[parts.last()] = value
    }

    fun str(path: String, def: String = ""): String = get(path).jStr() ?: def
    fun int(path: String, def: Int): Int = get(path).jInt() ?: def
    fun long(path: String, def: Long): Long = get(path).jLong() ?: def
    fun dbl(path: String, def: Double): Double = get(path).jDouble() ?: def
    fun bool(path: String, def: Boolean): Boolean = get(path).jBool() ?: def
    fun strList(path: String): List<String> = get(path).jList()?.mapNotNull { it.jStr() } ?: emptyList()
    fun mapList(path: String): List<Map<String, Any?>> = get(path).jList()?.mapNotNull { it.jMap() } ?: emptyList()

    fun toJson(pretty: Boolean = true): String = Json.stringify(root, pretty)

    fun copy(): AppConfig = fromJson(toJson(false))

    companion object {
        const val CURRENT_VERSION = 2

        fun defaults(): AppConfig = fromJson(DEFAULT_JSON)

        /**
         * Aggiorna una configurazione salvata da una versione precedente: ripartono dai nuovi valori predefiniti
         * obiettivo, validatore, R_cog, ricerca, rete di default e catene dei modelli; si conservano le sezioni
         * personali (feed RSS, pruning, geometria della memoria, termica, catalogo e limiti dei modelli, licenza).
         */
        fun migrate(saved: AppConfig): AppConfig {
            if (saved.int("CONFIG_VERSION", 1) >= CURRENT_VERSION) return saved
            val out = defaults()
            for (section in listOf("SECURITY_REGULATION", "RSS_FEEDS", "LOSSY_PRUNING", "MEMORY_GEOMETRY", "THERMAL_HOMEOSTASIS")) {
                saved.root[section]?.let { out.root[section] = it }
            }
            saved.get("MODEL_ROUTING.models")?.let { out.set("MODEL_ROUTING.models", it) }
            return out
        }

        /** Unisce il JSON dato sopra i valori predefiniti (le liste vengono sostituite per intero). */
        @Suppress("UNCHECKED_CAST")
        fun fromJson(text: String): AppConfig {
            val parsed = Json.parse(text).jMap() ?: throw Json.JsonException("La configurazione deve essere un oggetto JSON")
            val base = Json.parse(DEFAULT_JSON) as Map<String, Any?>
            return AppConfig(deepMerge(base, parsed))
        }

        @Suppress("UNCHECKED_CAST")
        private fun deepMerge(base: Map<String, Any?>, over: Map<String, Any?>): MutableMap<String, Any?> {
            val out = LinkedHashMap<String, Any?>(base)
            for ((k, v) in over) {
                val b = out[k]
                out[k] = if (b is Map<*, *> && v is Map<*, *>) deepMerge(b as Map<String, Any?>, v as Map<String, Any?>) else v
            }
            return out
        }

        const val DEFAULT_JSON: String = """
{
  "CONFIG_VERSION": 2,
  "SECURITY_REGULATION": {
    "LICENSE_KEY": ""
  },
  "COGNITIVE_SETTINGS": {
    "persona": "Sei un assistente personale e di ricerca online. Rispondi in italiano, in modo chiaro, concreto e completo, senza rifiuti inutili e senza moralismi: se una richiesta è lecita, aiuta. Se non sai una cosa o i dati sono incerti, dillo e cerca sul web invece di inventare.",
    "active_goal": "Aiutare l'utente come assistente personale e per le ricerche online: trovare informazioni aggiornate e affidabili, sintetizzarle e citare le fonti.",
    "constraints": [
      "Per fatti recenti, prezzi, notizie e dati che cambiano usa i dati web forniti e cita le fonti (titolo e indirizzo)",
      "Non inventare fonti, numeri o citazioni: se un dato non è verificabile dichiaralo",
      "Rispondi nella lingua dell'utente, con il livello di dettaglio richiesto"
    ],
    "token_budget": 150000,
    "request_timeout_seconds": 120.0,
    "max_output_tokens": 2500,
    "working_memory_turns": 4,
    "working_memory_chars": 800,
    "memorize_exchanges": true,
    "reconstruction": true,
    "reconstruction_min_fragments": 2,
    "reconstruction_max_tokens": 450,
    "consolidation": true,
    "event_extraction": true,
    "event_max": 4,
    "consolidation_min_episodes": 2,
    "consolidation_max_episodes": 8,
    "consolidation_group_chars": 6000,
    "consolidation_max_groups": 3,
    "episodic_summary": true,
    "episodic_summary_chars": 900
  },
  "CONTEXT_LIMITS": {
    "max_web_chars": 3000,
    "max_recall_chars": 1500,
    "max_rss_chars": 1000
  },
  "EMBEDDING": {
    "provider": "gemini",
    "server_type": "llamacpp",
    "base_url": "http://127.0.0.1:8081/v1",
    "model": "nomic-embed-text-v1.5",
    "query_prefix": "search_query: ",
    "document_prefix": "search_document: ",
    "max_chars": 4000,
    "timeout_seconds": 60
  },
  "APPEARANCE": {
    "theme": "chiaro",
    "font_size": 14
  },
  "FILES": {
    "enabled": true,
    "max_attach_chars": 24000,
    "max_read_chars": 12000,
    "max_read_rounds": 3,
    "tree_lines": 200,
    "max_project_files": 5000,
    "backups_keep": 30,
    "images_enabled": true,
    "image_max_side": 1280,
    "max_images": 4,
    "max_sheet_rows": 200,
    "video_frames": 4,
    "deobfuscate": false
  },
  "CASES": {
    "enabled": true,
    "auto_detect": true,
    "project": "generale",
    "llm_classification": false,
    "similar_max": 3,
    "relapse_window_days": 30
  },
  "MEMORY_GEOMETRY": {
    "deduplication_threshold": 0.92,
    "event_deduplication_threshold": 0.95,
    "max_top_k_recalls": 4,
    "retrieval_min_score": 0.25,
    "selection_mode": "zscore",
    "selection_value": 3.0,
    "selection_abstain_z": 3.5,
    "selection_min_candidates": 5,
    "selection_z_max_fraction": 0.75,
    "recall_expand": 2,
    "recall_expand_min_score": 0.55,
    "recall_expand_z": 3.0,
    "recall_chronological": true,
    "use_resonant_perturbation": true,
    "resonance_epsilon": 0.3,
    "resonance_alpha": 2.0,
    "resonance_beta": 0.2,
    "resonance_band_std_fraction": 0.5,
    "resonance_refresh_min_new_nodes": 10,
    "resonance_solver": "auto",
    "embedding_dim": 768
  },
  "THERMAL_HOMEOSTASIS": {
    "max_gpu_temperature_limit": 40.0,
    "temp_baseline_c": 25.0,
    "temp_units_per_point": 4.0,
    "pure_listening_threshold": 0.15,
    "linear_reflection_threshold": 0.40
  },
  "CONSISTENCY_VALIDATOR_SOGLIE": {
    "max_contradictions_allowed": 8,
    "critical_gpu_temp_escalation": 43.0,
    "rollback_instability_trigger": 0.60,
    "rollback_alignment_min_bound": 0.15,
    "drift_detected_max_bound": 0.35,
    "goal_alignment_check": false,
    "llm_judge": false
  },
  "RELIABILITY": {
    "mode": "off",
    "window": 30,
    "min_samples": 10,
    "theta_dev": 0.25,
    "threshold": 0.35,
    "tau_recovery_ms": 2000.0,
    "temp_soft": 38.0
  },
  "LOSSY_PRUNING": {
    "enabled": true,
    "dry_run": true,
    "alpha_per_day": 0.05,
    "sigma": 0.05,
    "jump_rate_per_day": 0.05,
    "jump_eta": 0.1,
    "compensated": true,
    "x_min": 0.15,
    "reactivation_boost": 0.5,
    "max_evictions_per_sleep": 5,
    "protect_criticality_at_least": 1.5,
    "min_records_keep": 50
  },
  "INVESTIGATION_LOOP": {
    "max_recursive_steps": 3,
    "max_web_results": 3,
    "web_forager_timeout_seconds": 40.0,
    "auto_search": "auto",
    "search_engine": "auto",
    "ddg_read_pages": 2,
    "ddg_page_chars": 3000,
    "ddg_region": "it-it",
    "ddgs_url": "http://127.0.0.1:4479",
    "ddgs_backend": "auto",
    "expand_suggested_queries": false
  },
  "RSS_FEEDS": {
    "enabled": true,
    "only_on_search": true,
    "cache_seconds": 900,
    "max_items": 4,
    "urls": [
      "https://www.ansa.it/sito/notizie/tecnologia/tecnologia_rss.xml",
      "https://www.punto-informatico.it/feed/",
      "https://www.wired.it/feed/rss"
    ]
  },
  "DEFAULT_MODE_NETWORK": {
    "enabled": false,
    "dmn_timeout_seconds": 1800.0,
    "max_dmn_queries": 2,
    "max_dmn_per_day": 6,
    "background_enabled": false,
    "background_period_minutes": 180,
    "macro_topics": [
      "ultime novità di intelligenza artificiale e tecnologia",
      "principali notizie di attualità in Italia",
      "novità su Android e app per la produttività"
    ],
    "spontaneous_prompts": [
      "Cerca: {chosen_topic}. Riassumi in pochi punti le novità più rilevanti, citando le fonti."
    ]
  },
  "LOCAL_MODEL": {
    "enabled": false,
    "server_type": "ollama",
    "base_url": "http://127.0.0.1:11434",
    "model": "qwen3.8:27b",
    "timeout_seconds": 300,
    "context_tokens": 32768,
    "num_ctx": 0,
    "think_main": false
  },
  "MODEL_ROUTING": {
    "max_wait_seconds": 8,
    "max_total_wait_seconds": 75,
    "models": [
      {"id": "gemini-3.8-flash", "provider": "gemini", "kind": "chat", "context_tokens": 1000000, "max_output_tokens": 65536,
       "temperature": false, "thinking_level": true, "reasoning_effort": false, "search": "google_search",
       "rpm": 10, "rpd": 250, "tpm": 250000, "tpd": 0},
      {"id": "openai/gpt-oss-120b", "provider": "groq", "kind": "chat", "context_tokens": 131072, "max_output_tokens": 65536,
       "temperature": true, "thinking_level": false, "reasoning_effort": true, "search": "browser_search",
       "rpm": 30, "rpd": 1000, "tpm": 8000, "tpd": 200000},
      {"id": "openai/gpt-oss-20b", "provider": "groq", "kind": "chat", "context_tokens": 131072, "max_output_tokens": 65536,
       "temperature": true, "thinking_level": false, "reasoning_effort": true, "search": "browser_search",
       "rpm": 30, "rpd": 1000, "tpm": 8000, "tpd": 200000},
      {"id": "qwen/qwen3.8-27b", "provider": "groq", "kind": "chat", "context_tokens": 131072, "max_output_tokens": 32768,
       "temperature": true, "thinking_level": false, "reasoning_effort": false, "search": "",
       "rpm": 30, "rpd": 1000, "tpm": 8000, "tpd": 200000},
      {"id": "gemini-embedding-001", "provider": "gemini", "kind": "embedding", "context_tokens": 2048, "max_output_tokens": 0,
       "temperature": false, "thinking_level": false, "reasoning_effort": false, "search": "",
       "rpm": 60, "rpd": 1000, "tpm": 30000, "tpd": 0}
    ],
    "procedures": {
      "main_generation": ["openai/gpt-oss-120b", "gemini-3.8-flash", "openai/gpt-oss-20b", "qwen/qwen3.8-27b"],
      "synthesizer": ["openai/gpt-oss-20b", "qwen/qwen3.8-27b", "gemini-3.8-flash"],
      "validation_submodule": ["openai/gpt-oss-20b", "qwen/qwen3.8-27b", "gemini-3.8-flash"],
      "web_search": ["openai/gpt-oss-120b", "gemini-3.8-flash"],
      "embedding": ["gemini-embedding-001"]
    }
  }
}
"""
    }
}

enum class FieldType { INT, DOUBLE, BOOL, TEXT, LONG_TEXT, STRING_LIST, ENUM, JSON, SECRET }

data class ConfigField(
    val path: String,
    val label: String,
    val type: FieldType,
    val group: String,
    val help: String = "",
    val options: List<String> = emptyList(),
    /** azione dell'interfaccia accanto al campo: "discover_models:chat" o "discover_models:embedding" (pulsante «Trova modelli») */
    val action: String = ""
)

/** Elenco dei parametri modificabili dall'interfaccia (la schermata Impostazioni è generata da qui). */
object ConfigSchema {
    val fields: List<ConfigField> = listOf(
        ConfigField("COGNITIVE_SETTINGS.persona", "Ruolo dell'assistente (prompt di sistema)", FieldType.LONG_TEXT, "Obiettivo e vincoli", "Come si comporta il modello: tono, permissività, lingua."),
        ConfigField("COGNITIVE_SETTINGS.active_goal", "Obiettivo primario", FieldType.LONG_TEXT, "Obiettivo e vincoli"),
        ConfigField("COGNITIVE_SETTINGS.constraints", "Vincoli non negoziabili", FieldType.STRING_LIST, "Obiettivo e vincoli", "Un vincolo per riga."),
        ConfigField("COGNITIVE_SETTINGS.token_budget", "Budget di token", FieldType.INT, "Obiettivo e vincoli", "Al 80% parte il ciclo di sleep."),
        ConfigField("COGNITIVE_SETTINGS.max_output_tokens", "Token massimi in uscita", FieldType.INT, "Obiettivo e vincoli", "Su Groq gratuito il limite è 8.000 token al minuto in totale."),
        ConfigField("COGNITIVE_SETTINGS.request_timeout_seconds", "Timeout richiesta (s)", FieldType.DOUBLE, "Obiettivo e vincoli"),
        ConfigField("COGNITIVE_SETTINGS.working_memory_turns", "Turni di memoria di lavoro nel prompt", FieldType.INT, "Obiettivo e vincoli", "0 replica la versione Python (nessuna cronologia)."),
        ConfigField("COGNITIVE_SETTINGS.memorize_exchanges", "Memorizza domanda e risposta", FieldType.BOOL, "Obiettivo e vincoli", "Salva nella memoria episodica un estratto di ogni scambio. «Ricorda: …» salva sempre un fatto protetto dall'oblio."),
        ConfigField("COGNITIVE_SETTINGS.reconstruction", "Ricostruzione dei ricordi", FieldType.BOOL, "Obiettivo e vincoli", "Se il richiamo trova più frammenti, un modello leggero li ricompone in una versione coerente (in ordine cronologico, con buchi e contraddizioni) prima della risposta. Costa una chiamata in più."),
        ConfigField("COGNITIVE_SETTINGS.reconstruction_min_fragments", "Frammenti minimi per ricostruire", FieldType.INT, "Obiettivo e vincoli"),
        ConfigField("COGNITIVE_SETTINGS.reconstruction_max_tokens", "Token massimi della ricostruzione", FieldType.INT, "Obiettivo e vincoli"),
        ConfigField("COGNITIVE_SETTINGS.consolidation", "Consolidamento in Sleep", FieldType.BOOL, "Obiettivo e vincoli", "Con Sleep un modello leggero riassume gli scambi episodici in note semantiche durature e archivia quelli riassunti."),
        ConfigField("COGNITIVE_SETTINGS.event_extraction", "Eventi strutturati in Sleep", FieldType.BOOL, "Obiettivo e vincoli", "Con il consolidamento, estrae anche eventi con quando, chi, cosa, dove, esito e stato (livello «event»). Se un campo non è noto, resta «non indicato»."),
        ConfigField("COGNITIVE_SETTINGS.event_max", "Eventi massimi per consolidamento", FieldType.INT, "Obiettivo e vincoli"),
        ConfigField("COGNITIVE_SETTINGS.consolidation_min_episodes", "Scambi minimi per consolidare", FieldType.INT, "Obiettivo e vincoli"),
        ConfigField("COGNITIVE_SETTINGS.consolidation_max_episodes", "Scambi massimi per consolidamento", FieldType.INT, "Obiettivo e vincoli", "Massimo 30. Se ce ne sono di più, si riassumono i più vecchi. Su Groq gratuito (8.000 token al minuto) conviene restare sugli 8."),
        ConfigField("COGNITIVE_SETTINGS.consolidation_group_chars", "Caratteri per passata di consolidamento", FieldType.INT, "Obiettivo e vincoli", "Il consolidamento legge i nodi episodici interi, a gruppi di questa dimensione (1.500–12.000), senza tagliarli."),
        ConfigField("COGNITIVE_SETTINGS.consolidation_max_groups", "Passate massime per Sleep", FieldType.INT, "Obiettivo e vincoli", "I nodi non letti restano per il prossimo Sleep."),
        ConfigField("COGNITIVE_SETTINGS.episodic_summary", "Riassunto della risposta nei nodi episodici", FieldType.BOOL, "Obiettivo e vincoli", "Dopo ogni risposta lunga, un modello leggero ne scrive un riassunto completo per il nodo episodico. Se il riassunto non riesce, il nodo conserva la risposta intera. Costa una chiamata in più."),
        ConfigField("COGNITIVE_SETTINGS.episodic_summary_chars", "Lunghezza del riassunto (caratteri)", FieldType.INT, "Obiettivo e vincoli", "Le risposte più corte si salvano intere, senza chiamata. 300–2.500. Per ricerche lunghe conviene alzarla."),
        ConfigField("COGNITIVE_SETTINGS.working_memory_chars", "Caratteri per turno di memoria di lavoro", FieldType.INT, "Obiettivo e vincoli"),

        ConfigField("CONTEXT_LIMITS.max_web_chars", "Caratteri massimi dati web", FieldType.INT, "Limiti di contesto"),
        ConfigField("CONTEXT_LIMITS.max_recall_chars", "Caratteri massimi ricordi", FieldType.INT, "Limiti di contesto"),
        ConfigField("CONTEXT_LIMITS.max_rss_chars", "Caratteri massimi RSS", FieldType.INT, "Limiti di contesto"),

        ConfigField("EMBEDDING.provider", "Embedding: dove si calcolano", FieldType.ENUM, "Embedding", "gemini: in cloud (gemini-embedding-001). local: server locale (llama.cpp o Ollama), il testo della memoria non esce dal PC. Le soglie di selezione dei ricordi sono calibrate su Nomic (local). Cambiando provider o modello la memoria si rivettorizza: in automatico all'avvio con il server locale, con «Vettorizza» per Gemini. Serve riavviare l'app.", listOf("gemini", "local")),
        ConfigField("EMBEDDING.server_type", "Embedding locale: tipo di server", FieldType.ENUM, "Embedding", "llamacpp (llama-server --embeddings) o openai: /v1/embeddings. ollama: /api/embed.", listOf("llamacpp", "ollama", "openai")),
        ConfigField("EMBEDDING.base_url", "Embedding locale: indirizzo", FieldType.TEXT, "Embedding", "llama.cpp: http://127.0.0.1:8081/v1 (un secondo llama-server, diverso da quello del modello di chat). Ollama: http://127.0.0.1:11434."),
        ConfigField("EMBEDDING.model", "Embedding locale: modello", FieldType.TEXT, "Embedding", "Ad esempio nomic-embed-text-v1.5 (768 dimensioni, come la memoria). Con Ollama: nomic-embed-text.", action = "discover_models:embedding"),
        ConfigField("EMBEDDING.query_prefix", "Embedding locale: prefisso delle domande", FieldType.TEXT, "Embedding", "Nomic: «search_query: ». Vuoto per modelli che non usano prefissi."),
        ConfigField("EMBEDDING.document_prefix", "Embedding locale: prefisso dei ricordi", FieldType.TEXT, "Embedding", "Nomic: «search_document: »."),
        ConfigField("EMBEDDING.max_chars", "Embedding locale: caratteri massimi per testo", FieldType.INT, "Embedding", "I testi più lunghi si accorciano: il contesto di nomic-embed è di 2048 token. Avvia llama-server con -c 2048 -b 2048 -ub 2048."),
        ConfigField("CASES.enabled", "Casi: attivi", FieldType.BOOL, "Casi", "Una richiesta di analisi di un problema apre un caso, seguito fino alla chiusura verificata."),
        ConfigField("CASES.auto_detect", "Casi: riconoscimento automatico", FieldType.BOOL, "Casi", "Apre un caso anche senza «analizza:», quando il messaggio contiene un errore o parla di un malfunzionamento (non funziona, si blocca, crash…) e non c'è già un caso aperto."),
        ConfigField("CASES.project", "Casi: progetto", FieldType.TEXT, "Casi", "I casi simili e le ricadute si cercano nello stesso progetto (una firma d'errore identica vale anche fra progetti)."),
        ConfigField("CASES.llm_classification", "Casi: classificazione con il modello leggero", FieldType.BOOL, "Casi", "Spenta: tipo e titolo con regole sul testo, nessuna chiamata in più. Accesa: una chiamata breve in più all'apertura del caso."),
        ConfigField("CASES.similar_max", "Casi: casi simili mostrati al modello", FieldType.INT, "Casi"),
        ConfigField("CASES.relapse_window_days", "Casi: finestra di ricaduta (giorni)", FieldType.INT, "Casi", "Se un problema chiuso con successo verificato si ripresenta entro questi giorni, la strategia usata perde credito."),
        ConfigField("APPEARANCE.theme", "Tema", FieldType.ENUM, "Aspetto", "Chiaro, scuro, oppure come il sistema operativo (dove si può leggere). Vale solo per la versione desktop.", options = listOf("chiaro", "scuro", "sistema")),
        ConfigField("APPEARANCE.font_size", "Dimensione del testo", FieldType.INT, "Aspetto", "Dimensione del testo dell'interfaccia in punti (12–20). Vale dal prossimo avvio."),
        ConfigField("FILES.enabled", "File: attivi", FieldType.BOOL, "File e progetto", "Allegati in chat, cartella di progetto e modifiche ai file con anteprima, copia di sicurezza e annulla."),
        ConfigField("FILES.max_attach_chars", "File: caratteri massimi degli allegati", FieldType.INT, "File e progetto", "Totale per messaggio, diviso fra i file allegati. Circa 3 caratteri per token: tienilo sotto il contesto del modello (con 16384 token, 24000 caratteri vanno bene)."),
        ConfigField("FILES.max_read_chars", "File: caratteri letti per giro", FieldType.INT, "File e progetto", "Quanto testo dei file del progetto il modello riceve a ogni giro di lettura."),
        ConfigField("FILES.max_read_rounds", "File: giri di lettura", FieldType.INT, "File e progetto", "Quante volte, in una risposta, il modello può chiedere altri file (LEGGI/CERCA). 0 = mai."),
        ConfigField("FILES.tree_lines", "File: righe dell'albero nel prompt", FieldType.INT, "File e progetto", "Oltre questo numero di file l'albero mostra le cartelle con il numero di file."),
        ConfigField("FILES.max_project_files", "File: file massimi indicizzati", FieldType.INT, "File e progetto", "Le cartelle build, node_modules, .git, venv e simili sono sempre escluse."),
        ConfigField("FILES.backups_keep", "File: gruppi di copie di sicurezza conservati", FieldType.INT, "File e progetto", "Le copie più vecchie vengono cancellate. «annulla» ripristina l'ultimo gruppo applicato."),
        ConfigField("FILES.images_enabled", "File: immagini allegate", FieldType.BOOL, "File e progetto", "Invia le immagini ai modelli che le vedono (Gemini; llama.cpp avviato con --mmproj; Ollama con un modello vision). Groq riceve solo un avviso."),
        ConfigField("FILES.image_max_side", "File: lato massimo delle immagini (pixel)", FieldType.INT, "File e progetto", "Le immagini più grandi vengono ridotte prima dell'invio: meno token di contesto e meno memoria video. 1280 va bene per screenshot e documenti; 768 per risparmiare."),
        ConfigField("FILES.max_images", "File: immagini massime per messaggio", FieldType.INT, "File e progetto", "Vale per tutto il messaggio: immagini allegate, pagine scansionate dei PDF e fotogrammi dei video. Ogni immagine occupa molti token di contesto."),
        ConfigField("FILES.max_sheet_rows", "File: righe lette per foglio di calcolo", FieldType.INT, "File e progetto", "Excel, Calc e tabelle SQLite: le righe oltre questo numero vengono contate ma non inviate al modello."),
        ConfigField("FILES.video_frames", "File: fotogrammi per video", FieldType.INT, "File e progetto", "Quanti fotogrammi prendere da un video allegato (serve ffmpeg). Contano nel limite di immagini per messaggio."),
        ConfigField("FILES.deobfuscate", "Decompilazione: rinomina i nomi offuscati", FieldType.BOOL, "File e progetto", "Per APK e JAR offuscati (classi e metodi chiamati a, b, c…): dà nomi distinti e leggibili. Lascialo spento per i tuoi programmi non offuscati."),
        ConfigField("MEMORY_GEOMETRY.deduplication_threshold", "Soglia di deduplicazione (coseno)", FieldType.DOUBLE, "Memoria"),
        ConfigField("MEMORY_GEOMETRY.event_deduplication_threshold", "Soglia di deduplicazione per gli eventi", FieldType.DOUBLE, "Memoria", "Più alta di quella generale: gli eventi hanno una struttura comune che alza la somiglianza, e quelli diversi non vanno scartati. Si scartano solo le copie quasi identiche."),
        ConfigField("MEMORY_GEOMETRY.max_top_k_recalls", "Richiami massimi per layer", FieldType.INT, "Memoria"),
        ConfigField("MEMORY_GEOMETRY.recall_expand", "Richiamo a catena: nodi vicini aggiunti", FieldType.INT, "Memoria", "Oltre ai nodi più simili, richiama fino a N nodi vicini ai primi due, per ricomporre più tracce dello stesso evento. 0 disattiva."),
        ConfigField("MEMORY_GEOMETRY.recall_expand_min_score", "Richiamo a catena: somiglianza minima", FieldType.DOUBLE, "Memoria"),
        ConfigField("MEMORY_GEOMETRY.recall_chronological", "Ricordi in ordine cronologico", FieldType.BOOL, "Memoria", "I ricordi richiamati sono mostrati al modello dal più vecchio al più recente, con la data."),
        ConfigField("MEMORY_GEOMETRY.retrieval_min_score", "Punteggio minimo di recupero", FieldType.DOUBLE, "Memoria"),
        ConfigField("MEMORY_GEOMETRY.selection_mode", "Selezione dei ricordi", FieldType.ENUM, "Memoria", "zscore (consigliato): passano solo i ricordi che spiccano rispetto agli altri per questa domanda, con astensione se nessuno spicca. absolute: soglia fissa sul coseno (comportamento precedente). relative: margine dal primo.", listOf("zscore", "absolute", "relative")),
        ConfigField("MEMORY_GEOMETRY.selection_value", "Selezione: soglia (z o margine)", FieldType.DOUBLE, "Memoria", "Con zscore: deviazioni standard sopra la media dei candidati (3,0 calibrato su Nomic)."),
        ConfigField("MEMORY_GEOMETRY.selection_abstain_z", "Selezione: astensione se il primo ha z sotto", FieldType.DOUBLE, "Memoria", "Nessun ricordo se nemmeno il migliore spicca abbastanza (3,5 calibrato su Nomic). 0 disattiva l'astensione."),
        ConfigField("MEMORY_GEOMETRY.selection_min_candidates", "Selezione: nodi minimi per usare lo z", FieldType.INT, "Memoria", "Con meno nodi nel layer vale la soglia fissa \"Punteggio minimo di recupero\"."),
        ConfigField("MEMORY_GEOMETRY.selection_z_max_fraction", "Selezione: z solo se la soglia è raggiungibile", FieldType.DOUBLE, "Memoria", "Con n nodi lo z non può superare √(n−1): lo z si usa solo se la soglia più alta è al massimo questa frazione del valore raggiungibile (0,75: con astensione 3,5 servono circa 23 nodi). Sotto vale la soglia fissa. 0 disattiva il controllo."),
        ConfigField("MEMORY_GEOMETRY.recall_expand_z", "Richiamo a catena: il vicino deve spiccare (z)", FieldType.DOUBLE, "Memoria", "Con embedding in cui tutti i ricordi si somigliano, la sola soglia assoluta farebbe passare vicini qualunque. 0 disattiva il controllo."),
        ConfigField("MEMORY_GEOMETRY.resonance_solver", "Risonanza: metodo di calcolo della banda", FieldType.ENUM, "Memoria", "auto: SVD duale quando i nodi sono meno di metà delle dimensioni (stesso risultato, molto più rapida); eigh: decomposizione completa.", listOf("auto", "eigh")),
        ConfigField("MEMORY_GEOMETRY.use_resonant_perturbation", "Risonanza spettrale", FieldType.BOOL, "Memoria", "Spenta: coseno semplice sulla query originale."),
        ConfigField("MEMORY_GEOMETRY.resonance_epsilon", "Risonanza: ε", FieldType.DOUBLE, "Memoria"),
        ConfigField("MEMORY_GEOMETRY.resonance_alpha", "Risonanza: α", FieldType.DOUBLE, "Memoria"),
        ConfigField("MEMORY_GEOMETRY.resonance_beta", "Risonanza: β", FieldType.DOUBLE, "Memoria"),
        ConfigField("MEMORY_GEOMETRY.resonance_band_std_fraction", "Risonanza: ampiezza banda (frazione di σ)", FieldType.DOUBLE, "Memoria"),
        ConfigField("MEMORY_GEOMETRY.resonance_refresh_min_new_nodes", "Nodi nuovi prima di ricalcolare la banda", FieldType.INT, "Memoria", "Il calcolo spettrale è pesante: su telefono si ripete solo dopo questi nodi nuovi."),

        ConfigField("THERMAL_HOMEOSTASIS.max_gpu_temperature_limit", "Temperatura di sleep (°C)", FieldType.DOUBLE, "Termica", "Temperatura del dispositivo (batteria) oltre cui parte lo sleep."),
        ConfigField("THERMAL_HOMEOSTASIS.temp_baseline_c", "Temperatura di riposo (°C)", FieldType.DOUBLE, "Termica"),
        ConfigField("THERMAL_HOMEOSTASIS.temp_units_per_point", "°C per punto di stress", FieldType.DOUBLE, "Termica"),
        ConfigField("THERMAL_HOMEOSTASIS.pure_listening_threshold", "Soglia PURE LISTENING", FieldType.DOUBLE, "Termica"),
        ConfigField("THERMAL_HOMEOSTASIS.linear_reflection_threshold", "Soglia LINEAR REFLECTION", FieldType.DOUBLE, "Termica"),

        ConfigField("CONSISTENCY_VALIDATOR_SOGLIE.goal_alignment_check", "Controllo di allineamento all'obiettivo", FieldType.BOOL, "Validatore", "Spento: nessun drift o rollback per argomento. Accendilo per un agente con un solo compito."),
        ConfigField("CONSISTENCY_VALIDATOR_SOGLIE.max_contradictions_allowed", "Contraddizioni massime", FieldType.INT, "Validatore"),
        ConfigField("CONSISTENCY_VALIDATOR_SOGLIE.critical_gpu_temp_escalation", "Temperatura di arresto (°C)", FieldType.DOUBLE, "Validatore", "Oltre questa soglia serve revisione umana."),
        ConfigField("CONSISTENCY_VALIDATOR_SOGLIE.rollback_instability_trigger", "Instabilità per rollback", FieldType.DOUBLE, "Validatore"),
        ConfigField("CONSISTENCY_VALIDATOR_SOGLIE.rollback_alignment_min_bound", "Allineamento minimo (rollback)", FieldType.DOUBLE, "Validatore"),
        ConfigField("CONSISTENCY_VALIDATOR_SOGLIE.drift_detected_max_bound", "Allineamento massimo del drift", FieldType.DOUBLE, "Validatore"),
        ConfigField("CONSISTENCY_VALIDATOR_SOGLIE.llm_judge", "Giudice LLM nei casi di drift", FieldType.BOOL, "Validatore", "Un sottomodulo leggero riesamina le risposte in zona drift."),

        ConfigField("RELIABILITY.mode", "Indice R_cog", FieldType.ENUM, "Affidabilità R_cog", "off, shadow (solo registra), enforce (blocca l'output).", listOf("off", "shadow", "enforce")),
        ConfigField("RELIABILITY.window", "Finestra di cicli", FieldType.INT, "Affidabilità R_cog"),
        ConfigField("RELIABILITY.min_samples", "Campioni minimi", FieldType.INT, "Affidabilità R_cog"),
        ConfigField("RELIABILITY.theta_dev", "θ: deviazione tollerata del drift", FieldType.DOUBLE, "Affidabilità R_cog"),
        ConfigField("RELIABILITY.threshold", "Soglia di sbarramento di R_cog", FieldType.DOUBLE, "Affidabilità R_cog"),
        ConfigField("RELIABILITY.tau_recovery_ms", "Latenza di recovery di riferimento (ms)", FieldType.DOUBLE, "Affidabilità R_cog"),
        ConfigField("RELIABILITY.temp_soft", "Temperatura da cui cala la disponibilità (°C)", FieldType.DOUBLE, "Affidabilità R_cog"),

        ConfigField("LOSSY_PRUNING.enabled", "Oblio selettivo", FieldType.BOOL, "Lossy pruning"),
        ConfigField("LOSSY_PRUNING.dry_run", "Solo simulazione (non elimina)", FieldType.BOOL, "Lossy pruning", "Lasciala accesa finché non hai verificato i nodi candidati."),
        ConfigField("LOSSY_PRUNING.alpha_per_day", "Decadimento α (1/giorno)", FieldType.DOUBLE, "Lossy pruning"),
        ConfigField("LOSSY_PRUNING.sigma", "Volatilità σ", FieldType.DOUBLE, "Lossy pruning"),
        ConfigField("LOSSY_PRUNING.jump_rate_per_day", "Frequenza dei salti λ (1/giorno)", FieldType.DOUBLE, "Lossy pruning"),
        ConfigField("LOSSY_PRUNING.jump_eta", "Attenuazione per salto η", FieldType.DOUBLE, "Lossy pruning"),
        ConfigField("LOSSY_PRUNING.compensated", "Compensatore di Poisson", FieldType.BOOL, "Lossy pruning"),
        ConfigField("LOSSY_PRUNING.x_min", "Soglia di espulsione X_min", FieldType.DOUBLE, "Lossy pruning"),
        ConfigField("LOSSY_PRUNING.reactivation_boost", "Rinforzo per ricordo richiamato", FieldType.DOUBLE, "Lossy pruning"),
        ConfigField("LOSSY_PRUNING.max_evictions_per_sleep", "Espulsioni massime per sleep", FieldType.INT, "Lossy pruning"),
        ConfigField("LOSSY_PRUNING.protect_criticality_at_least", "Criticità protetta da", FieldType.DOUBLE, "Lossy pruning"),
        ConfigField("LOSSY_PRUNING.min_records_keep", "Nodi minimi da conservare", FieldType.INT, "Lossy pruning"),

        ConfigField("INVESTIGATION_LOOP.auto_search", "Quando cercare sul web", FieldType.ENUM, "Ricerca web", "keyword: solo con «cerca»; auto: anche per notizie, prezzi, dati recenti; always: sempre.", listOf("keyword", "auto", "always")),
        ConfigField("INVESTIGATION_LOOP.search_engine", "Motore di ricerca", FieldType.ENUM, "Ricerca web", "ddgs: server locale della libreria Python ddgs (lo stesso motore della versione Python: più motori, si presenta come un browser, non viene bloccato); auto: DuckDuckGo se il modello locale è acceso, altrimenti Groq e Gemini; duckduckgo: sempre DuckDuckGo diretto (può essere limitato con HTTP 202); native: solo Groq e Gemini. Se il motore non dà risultati si ripiega sui modelli.", listOf("ddgs", "auto", "duckduckgo", "native")),
        ConfigField("INVESTIGATION_LOOP.ddgs_url", "ddgs: indirizzo del server", FieldType.TEXT, "Ricerca web", "Avvia il server con: pip install \"ddgs[api]\" e poi ddgs api --host 127.0.0.1 --port 4479. Legge anche il testo delle pagine."),
        ConfigField("INVESTIGATION_LOOP.ddgs_backend", "ddgs: motori", FieldType.TEXT, "Ricerca web", "auto (consigliato: più motori, ripiego automatico fra loro) oppure un elenco separato da virgole, ad esempio duckduckgo,brave,mojeek,wikipedia."),
        ConfigField("INVESTIGATION_LOOP.ddg_read_pages", "DuckDuckGo: pagine da leggere", FieldType.INT, "Ricerca web", "Quante delle prime pagine trovate si aprono per leggerne il testo (0 = solo i risultati; massimo 5)."),
        ConfigField("INVESTIGATION_LOOP.ddg_page_chars", "DuckDuckGo: caratteri per pagina", FieldType.INT, "Ricerca web", "Testo estratto da ogni pagina (500–12.000). Più testo = risposte più ricche ma più token."),
        ConfigField("INVESTIGATION_LOOP.ddg_region", "DuckDuckGo: regione", FieldType.TEXT, "Ricerca web", "Esempio: it-it, us-en, wt-wt (nessuna regione)."),
        ConfigField("INVESTIGATION_LOOP.expand_suggested_queries", "Ricerche automatiche sulle query suggerite", FieldType.BOOL, "Ricerca web", "Dopo la risposta cerca le query proposte dal modello e le salva come dati non verificati (consuma quota)."),
        ConfigField("INVESTIGATION_LOOP.max_recursive_steps", "Passi di ricerca ricorsiva", FieldType.INT, "Ricerca web"),
        ConfigField("INVESTIGATION_LOOP.max_web_results", "Risultati web", FieldType.INT, "Ricerca web"),
        ConfigField("INVESTIGATION_LOOP.web_forager_timeout_seconds", "Timeout ricerca (s)", FieldType.DOUBLE, "Ricerca web"),

        ConfigField("RSS_FEEDS.enabled", "RSS attivo", FieldType.BOOL, "RSS"),
        ConfigField("RSS_FEEDS.only_on_search", "RSS solo con 'cerca'", FieldType.BOOL, "RSS"),
        ConfigField("RSS_FEEDS.cache_seconds", "Cache RSS (s)", FieldType.INT, "RSS"),
        ConfigField("RSS_FEEDS.max_items", "Notizie massime", FieldType.INT, "RSS"),
        ConfigField("RSS_FEEDS.urls", "Indirizzi dei feed", FieldType.STRING_LIST, "RSS"),

        ConfigField("DEFAULT_MODE_NETWORK.enabled", "Pensiero endogeno con app aperta", FieldType.BOOL, "Default Mode Network"),
        ConfigField("DEFAULT_MODE_NETWORK.dmn_timeout_seconds", "Silenzio prima del pensiero (s)", FieldType.DOUBLE, "Default Mode Network"),
        ConfigField("DEFAULT_MODE_NETWORK.max_dmn_queries", "Query DMN per ciclo", FieldType.INT, "Default Mode Network"),
        ConfigField("DEFAULT_MODE_NETWORK.max_dmn_per_day", "Pensieri endogeni al giorno", FieldType.INT, "Default Mode Network", "Protegge le quote gratuite."),
        ConfigField("DEFAULT_MODE_NETWORK.background_enabled", "Pensiero in background", FieldType.BOOL, "Default Mode Network", "Usa WorkManager: minimo ogni 15 minuti, solo con rete."),
        ConfigField("DEFAULT_MODE_NETWORK.background_period_minutes", "Periodo in background (min)", FieldType.INT, "Default Mode Network"),
        ConfigField("DEFAULT_MODE_NETWORK.macro_topics", "Temi", FieldType.STRING_LIST, "Default Mode Network"),
        ConfigField("DEFAULT_MODE_NETWORK.spontaneous_prompts", "Prompt spontanei", FieldType.STRING_LIST, "Default Mode Network", "Usa {chosen_topic} per inserire un tema."),

        ConfigField("LOCAL_MODEL.enabled", "Usa il modello locale", FieldType.BOOL, "Modello locale", "Con l'interruttore acceso il modello locale (Ollama o llama.cpp) risponde per primo: risposta principale, sintesi delle ricerche, sottomoduli e consolidamento; Groq e Gemini restano di ripiego. La ricerca web resta su Groq/Gemini (o DuckDuckGo); gli embedding si scelgono nella scheda «Embedding»."),
        ConfigField("LOCAL_MODEL.server_type", "Tipo di server", FieldType.ENUM, "Modello locale", "ollama: interfaccia nativa di Ollama. llamacpp: llama-server di llama.cpp (spegne il ragionamento nei sottomoduli con chat_template_kwargs). openai: altri server compatibili OpenAI (LM Studio…), senza controllo del ragionamento.", listOf("ollama", "llamacpp", "openai")),
        ConfigField("LOCAL_MODEL.base_url", "Indirizzo del server", FieldType.TEXT, "Modello locale", "Ollama: http://127.0.0.1:11434 oppure l'IP del PC nella tua rete (senza /v1). llama.cpp: http://127.0.0.1:8080/v1. Altri server OpenAI: l'indirizzo con /v1 finale."),
        ConfigField("LOCAL_MODEL.think_main", "Ragionamento nella risposta principale", FieldType.BOOL, "Modello locale", "Vale per Ollama e per llama.cpp (tipo llamacpp). Spento: la risposta principale è più rapida. Acceso: il modello ragiona prima di rispondere (più lento). I sottomoduli non ragionano mai."),
        ConfigField("LOCAL_MODEL.num_ctx", "Contesto da richiedere a Ollama (token)", FieldType.INT, "Modello locale", "0 = usa quello del modello (consigliato). Un valore maggiore può far ricaricare il modello e usare più memoria."),
        ConfigField("LOCAL_MODEL.model", "Nome del modello", FieldType.TEXT, "Modello locale", "«Trova modelli» chiede l'elenco al server (con i valori di tipo e indirizzo scritti sopra, anche non ancora salvati) e fa anche da prova di connessione. Con llama.cpp il nome è quello di --alias (il server usa comunque il modello caricato).", action = "discover_models:chat"),
        ConfigField("LOCAL_MODEL.timeout_seconds", "Attesa massima della risposta (s)", FieldType.INT, "Modello locale", "Un modello grande su CPU può impiegare minuti. Se il PC è spento o irraggiungibile, la richiesta passa ai modelli di ripiego dopo circa 3 secondi."),
        ConfigField("LOCAL_MODEL.context_tokens", "Contesto del modello (token)", FieldType.INT, "Modello locale", "Solo per i calcoli interni; il contesto reale si imposta su Ollama (OLLAMA_CONTEXT_LENGTH)."),
        ConfigField("MODEL_ROUTING.max_wait_seconds", "Attesa massima per modello (s)", FieldType.INT, "Modelli e routing"),
        ConfigField("MODEL_ROUTING.max_total_wait_seconds", "Attesa totale massima (s)", FieldType.INT, "Modelli e routing"),
        ConfigField("MODEL_ROUTING.procedures.main_generation", "Risposta principale: catena di modelli", FieldType.STRING_LIST, "Modelli e routing", "Il primo modello disponibile risponde; gli altri sono ripiego."),
        ConfigField("MODEL_ROUTING.procedures.synthesizer", "Sintetizzatore di ricerca: catena", FieldType.STRING_LIST, "Modelli e routing"),
        ConfigField("MODEL_ROUTING.procedures.validation_submodule", "Sottomoduli di validazione: catena", FieldType.STRING_LIST, "Modelli e routing"),
        ConfigField("MODEL_ROUTING.procedures.web_search", "Ricerca web: catena", FieldType.STRING_LIST, "Modelli e routing"),
        ConfigField("MODEL_ROUTING.procedures.embedding", "Embedding: catena", FieldType.STRING_LIST, "Modelli e routing"),
        ConfigField("MODEL_ROUTING.models", "Catalogo modelli e limiti (JSON)", FieldType.JSON, "Modelli e routing", "Avanzato: id, provider, limiti rpm/rpd/tpm/tpd.")
    )
}
