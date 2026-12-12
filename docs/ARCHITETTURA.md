# Architettura

## Corrispondenza con la versione Python

| Python | Kotlin (`core/…`) | Note |
|---|---|---|
| `LocalSyntheticConsciousness.process_interaction` | `Engine.kt` `ConsciousnessEngine.runCycle` | stesse fasi: percezione, pianificazione, esecuzione, verifica, esito |
| `StratifiedContextMemory` | `Memory.kt` | dedup 0,92 per layer, top-k 4, punteggio minimo 0,25, risonanza spettrale |
| `atomic_save_state` (payload + matrice) | `Store.kt` `StateStore` | un solo file `stato.csn` (JSON + float32 + CRC32), `.bak`, `ATOMIC_MOVE`, fsync |
| `LsnTransactionManager` | `Transactions.kt` | registro append-only con catena di hash, UNDO per id, recupero delle transazioni orfane all'avvio |
| `ConsistencyValidator` | `Validator.kt` | stessi codici di esito; giudice LLM opzionale in zona DRIFT |
| `PhysicalInteroception` (GPU Linux) | `Interoception.kt` + `AndroidInteroception` | batteria/stato termico, tempo CPU del processo, pressione RAM |
| `WebForager`, `RssReader` | `Search.kt` | ricerca nativa dei provider; RSS/Atom con DOCTYPE rifiutato |
| clausola di licenza | `License.kt` | stesso algoritmo e stesso sale |
| *(nuovo)* R_cog | `Reliability.kt` | `R = A · R̄_tx · (1 − σ²/((1−q²)θ²))₊`, modi off / shadow / enforce |
| *(nuovo)* lossy pruning | `Pruning.kt` | SDE con salti di Poisson e compensatore, soluzione esatta per passo; simulazione di default |

## Instradamento e quote

`Router.kt` prova i modelli della catena nell'ordine configurato. Per ciascuno controlla (finestre mobili, `RateLimiter.kt`)
richieste e token al minuto e al giorno; salta il modello se la richiesta non può mai passare (es. un prompt oltre gli 8.000 token/minuto
del piano gratuito Groq) o se manca la chiave; su 429 imposta una pausa e passa al successivo; se tutti sono in attesa aspetta il più vicino
entro `max_total_wait_seconds`. Ogni modello Groq ha un proprio bucket di quota.

Scelte di progetto:

- **gpt-oss-120b** sulla risposta principale e sulla ricerca web (browser_search); **Gemini 3.8 Flash** come ripiego automatico quando Groq è in pausa o il prompt supera gli 8.000 token al minuto.
- **gpt-oss-20b** sui sottomoduli leggeri (giudice, sintetizzatore): richieste brevi, veloci, che non consumano la quota di Gemini.
- **gpt-oss-120b** per la ricerca web di ripiego e come secondo modello di risposta.
- **Qwen3.8-27b** in coda: anteprima, dati di quota incoerenti.
- **Embedding** solo Gemini (`gemini-embedding-001`, 768 dimensioni, rinormalizzato); spazio diverso da `nomic-embed-text`, quindi la memoria importata va rivettorizzata.
- Gemini 3.x: la temperatura viene omessa e il livello di pensiero (`thinkingLevel`) segue lo stato interno (LOW/MEDIUM/HIGH).

## Differenze volute rispetto a Python

1. Ricerca web con gli strumenti nativi dei provider invece di DuckDuckGo.
2. Se il sintetizzatore non è raggiungibile la ricerca ricorsiva si ferma (in Python il fallback restituiva il prompt stesso e chiudeva il ciclo per caso).
3. Il drift per R_cog usa il coseno tra embedding di risposta e obiettivo; senza embedding ripiega sull'allineamento del validatore.
4. In caso di annullamento o interruzione del ciclo con modifiche non confermate, queste vengono annullate (UNDO), non solo chiuse con ABORT.
5. Memoria di lavoro opzionale nel prompt (`working_memory_turns`, 0 = come Python).
6. Tetto giornaliero ai pensieri endogeni (`max_dmn_per_day`) per le quote gratuite.
7. Il pruning parte in **simulazione** (`dry_run`): i candidati compaiono in Stato; si attiva l'eliminazione solo dopo averli verificati.

## Test

`./gradlew :core:test` — 45 test: JSON, utilità, vettori di licenza confrontati con Python, autovalori, banda di risonanza, validatore,
R_cog, statistiche del pruning (media del processo con compensatore), finestre di quota, memoria (dedup, recupero, salvataggio, fallback `.bak` su CRC errato),
transazioni (commit/undo/DELETE annullato), recupero all'avvio, manomissione della catena di hash, provider contro risposte simulate,
router (ripiego, quote, ricerca, chiavi mancanti), RSS (incluso rifiuto di DOCTYPE), motore end-to-end con modelli finti
(ciclo normale, giudice, revisione umana, blocco R_cog, ricerca, sleep, budget, modelli giù, DMN, ripresa dopo crash).

Il livello Android (`app/`) non è coperto da test automatici: viene compilato dal workflow.

## Profilo «assistente» (versione 6.2)

Valori predefiniti più permissivi: ruolo di assistente di ricerca (`persona`), controllo di allineamento all'obiettivo spento (niente drift/rollback per argomento),
giudice LLM spento, R_cog spento, ricerca web automatica per i dati recenti, pensiero endogeno spento, memoria dello scambio e comando «Ricorda: …» (nota protetta, criticità 2).
Si possono riaccendere dalle Impostazioni. Una configurazione salvata da una versione precedente viene migrata al primo avvio (copia in `config.v1.json`).
