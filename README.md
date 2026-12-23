# Coscienza Analitica — app Android

Porting di `coscienza_core.py` (Project Coscienza v6.0 Analitica PRO, versione corretta) in un'app Android nativa
(Kotlin, Jetpack Compose). Il modello gira in cloud tramite le API gratuite di **Gemini** e **Groq**; tutto il resto
(memoria vettoriale, transazioni, validatore, indice R_cog, oblio selettivo, rete di default) gira sul telefono.

## Compilare su GitHub

1. Crea un repository su GitHub e carica il contenuto di questa cartella (`git init`, `git add .`, `git commit`, `git push`).
2. Apri la scheda **Actions**: il workflow *Build Android* parte da solo a ogni push. Esegue prima i test JUnit del nucleo,
   poi compila l'APK.
3. A fine esecuzione scarica l'APK da **Artifacts** → `coscienza-debug-apk`, copialo sul telefono e installalo
   (serve consentire l'installazione da fonti sconosciute).

Release firmata (facoltativa): crea un keystore (`keytool -genkey -v -keystore release.jks -alias coscienza -keyalg RSA -keysize 2048 -validity 10000`)
e aggiungi nei *Secrets* del repository `ANDROID_KEYSTORE_BASE64` (`base64 -w0 release.jks`), `ANDROID_KEYSTORE_PASSWORD`,
`ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`. Con un tag `v*` l'APK firmato viene pubblicato in *Releases*.

Compilazione in locale: `./gradlew :core:test :app:assembleDebug` (JDK 17 e Android SDK 35).

## Prima configurazione

1. **Impostazioni → Chiavi API**: inserisci la chiave Gemini (Google AI Studio) e la chiave Groq (console.groq.com). Sono cifrate con l'Android Keystore.
2. Scrivi in **Chat**. È un assistente personale e di ricerca: per notizie, prezzi, meteo, link o richieste come «cerca/trova» consulta il web da solo (Impostazioni → Ricerca web → «Quando cercare»). «Ricorda: …» salva un fatto nella memoria, protetto dall'oblio.
3. **Memoria → Importa JSON** accetta anche `ltm_architecture_v6_payload.json` della versione Python. I nodi importati non hanno un vettore compatibile
   (embedding diversi da `nomic-embed-text`): premi **Vettorizza** per rigenerarli (più passaggi se la quota gratuita finisce).

## Instradamento dei modelli

| Procedura | Catena (primo disponibile, poi ripiego) |
|---|---|
| Risposta principale | **gpt-oss-120b** → gemini-3.8-flash → gpt-oss-20b → qwen3.8-27b |
| Sottomoduli di validazione (giudice di coerenza) | gpt-oss-20b → qwen3.8-27b → gemini-3.8-flash |
| Sintetizzatore della ricerca ricorsiva | gpt-oss-20b → qwen3.8-27b → gemini-3.8-flash |
| Ricerca web | **gpt-oss-120b** (browser_search) → gemini-3.8-flash (Google Search) |
| Embedding | gemini-embedding-001 (768 dimensioni) |

Le catene e i limiti (RPM/RPD/TPM/TPD) si modificano in **Impostazioni → Modelli e routing**. Vedi `docs/ARCHITETTURA.md`.

## Licenza

Per l'uso personale il controllo è disattivato. Per attivarlo: compila con `-PenforceLicense=true` (o avvia il workflow a mano
con l'opzione). L'app mostra un codice `REQ-…`; genera la chiave con `python3 tools/genera_licenza.py REQ-… 2026-12-31`.
L'algoritmo è identico a quello della versione Python ed è un deterrente, non una protezione robusta.

## Struttura

- `core/` — nucleo in Kotlin puro (testabile senza Android): configurazione, memoria, transazioni, validatore, R_cog, pruning, routing, motore.
- `app/` — interfaccia Compose, Keystore, interocezione del telefono, WorkManager (pensiero in background).
- `tools/genera_licenza.py` — generatore di chiavi.

## Novità 6.2.1 — azzerare il contesto
- **Chat → «Nuova»**: cancella la chat mostrata e azzera il contesto di lavoro del modello (gli ultimi turni inviati nel prompt). La memoria a lungo termine resta.
- **Memoria → «Svuota episodica» / «Svuota tutto»**: elimina in blocco i nodi salvati (con conferma). Esporta prima il JSON se vuoi una copia.
- «Sleep» consolida e azzera la memoria di lavoro, ma non cancella il testo della chat né i ricordi.

## Novità 6.3.0 — consolidamento vero in Sleep
- Con **Sleep**, un modello leggero (la catena dei sottomoduli: gpt-oss-20b → Qwen → Gemini) riassume gli scambi episodici in 1–5 note semantiche (fatti stabili, preferenze, interessi), poi **archivia** gli episodici riassunti. Se il riassunto fallisce o non viene registrato, non si cancella nulla.
- La vecchia nota tecnica «Consolidamento ciclo N…» non entra più nella memoria (resta nel log).
- Impostazioni → «Obiettivo e vincoli»: attiva/disattiva il consolidamento, scambi minimi (2) e massimi (12) per volta.
- **Memoria**: tocca una scheda per leggerla per intero.

## Novità 6.4.0 — memoria più ricostruttiva
- **Richiamo a catena**: oltre ai nodi più simili alla domanda, si richiamano fino a 2 nodi vicini ai primi due (altre tracce dello stesso evento), anche se la domanda non somiglia loro direttamente. Impostazioni → Memoria: «Richiamo a catena» (0 = disattivato) e somiglianza minima (0,55).
- **Ordine cronologico**: i ricordi arrivano al modello dal più vecchio al più recente, separati da «•» e con la data. Se il testo supera il limite di caratteri, si accorcia ogni ricordo invece di tagliare i più recenti.
- Con più ricordi per volta, conviene alzare «Caratteri massimi richiamo» (Limiti di contesto) se non basta; su Groq gratuito attenzione ai 8.000 token al minuto.

## Novità 6.5.0 — ricostruzione dei ricordi
- Quando il richiamo trova **almeno 2 frammenti**, un sottomodulo leggero (gpt-oss-20b → Qwen → Gemini) li ricompone in 3-6 frasi coerenti, in ordine cronologico, con le date; se due frammenti si contraddicono prevale il più recente (segnalato) e dice che cosa NON risulta. La ricostruzione entra nel prompt del modello principale insieme ai frammenti originali, che restano la fonte di riferimento.
- Non inventa: se i frammenti non c'entrano con la domanda, non viene aggiunto nulla. Non si salva in memoria. Non parte per i pensieri endogeni.
- Costa una chiamata in più per risposta (solo quando serve). Impostazioni → «Obiettivo e vincoli»: attiva/disattiva, frammenti minimi, token massimi.

## Novità 6.6.0 — eventi strutturati (fasi A e B)
- **Estrazione a Sleep**: nella stessa chiamata del consolidamento, il modello leggero scrive anche fino a 4 **eventi** con *quando, chi, cosa, dove, esito, stato (aperto/chiuso)* e importanza 1–3. I campi non noti restano «non indicato»: niente invenzioni. Se manca la data, si usa quella della conversazione.
- Gli eventi sono nodi del nuovo livello **event** (testo `[EVENTO] quando: … | chi: … | cosa: …`), quindi esportabili, filtrabili in Memoria e compatibili con il file di stato esistente. L'importanza alza la criticità del nodo (1,0 / 1,5 / 2,0).
- **Richiamo**: gli eventi vengono cercati come gli altri livelli e arrivano al modello in un blocco `memoria_eventi`; partecipano anche alla ricostruzione dei ricordi.
- Impostazioni → «Obiettivo e vincoli»: attiva/disattiva e numero massimo di eventi.
- Non ancora: fusione di eventi simili (fase C). Per ora un evento quasi identico a uno esistente (somiglianza ≥ 0,92) viene scartato.

## 6.6.1
- Soglia di deduplicazione propria per gli **eventi** (0,95, Impostazioni → Memoria): gli eventi diversi ma con la stessa struttura non vengono più scartati; restano scartate solo le copie quasi identiche. Gli eventi non vengono mai fusi.

## Novità 6.7.0 — il consolidamento riassume le ricerche
- Le note semantiche di Sleep ora sono di due tipi: **Ricerca** («Ricerca su <argomento> (<data>): sintesi dei risultati, dati chiave e fonti») e **Utente** (solo fatti stabili, preferenze dichiarate, progetti). Riassume il contenuto trovato, non le domande; i dati che cambiano (prezzi, tassi, notizie) sono scritti con la data in cui sono stati trovati.
- L'episodico conserva più risposta (900 caratteri invece di 400; Impostazioni → «Caratteri della risposta salvati nell'episodico»), perché il riassunto parta dai risultati e non da un estratto tagliato.
- Per ogni scambio il consolidamento legge fino a 1.300 caratteri; il numero massimo di scambi per volta scende a 8 (Groq gratuito: 8.000 token al minuto).

## 6.7.1 — Sleep svuota anche la chat
- Rimosso il pulsante «Nuova». Lo **Sleep manuale** (pulsante «Sleep» o «dormi» scritto in chat) ora fa tutto: consolida la memoria, azzera la memoria di lavoro del modello e svuota la chat mostrata; resta solo il messaggio con l'esito del consolidamento.
- Lo Sleep automatico (budget di token esaurito) e quello in background non toccano la chat.
- La cronologia completa delle risposte resta nella sezione Copioni; i ricordi restano in Memoria.

## 6.7.2 — gli eventi vengono dalle risposte
- Il consolidamento ricava gli **eventi** (quando, chi, cosa, dove, esito, stato) dal contenuto delle **risposte** del modello, non da ciò che dice o chiede l'utente. L'utente non è il protagonista dell'evento (niente `chi=utente`); le informazioni sull'utente restano nelle note «Utente».

## Novità 6.8.0 — episodici = riassunto completo della risposta, e restano dopo Sleep
- Dopo ogni risposta **più lunga** del limite (Impostazioni → «Lunghezza del riassunto», 900 caratteri, regolabile 300–2.500), un modello leggero (gpt-oss-20b → Qwen → Gemini) ne scrive un **riassunto completo** (fatti, cifre, nomi, date, conclusioni, fonti) che diventa il testo del nodo episodico. Le risposte più corte si salvano intere, senza chiamata.
- **Nessun troncamento**: se il riassunto fallisce, è vuoto o supera di 1,6 volte il limite, il nodo conserva la **risposta intera**.
- **Sleep non elimina più gli episodici**: li segna come «consolidati» (etichetta nella scheda in Memoria) e non li rilegge allo Sleep successivo. Il consolidamento legge i nodi interi, a gruppi di circa 6.000 caratteri (fino a 3 passate per Sleep).
- Costo: una chiamata in più per ogni risposta lunga (circa 1.000–1.500 token). Il campo `consolidated` si aggiunge ai nodi: i file di stato esistenti restano validi.

## Novità 6.9.0 — modello locale (Ollama) con interruttore
- Nuova scheda **Impostazioni → Modello locale**: interruttore «Usa il modello locale», indirizzo del server (ad esempio `http://192.168.1.50:11434/v1`), nome del modello (come in `ollama list`, ad esempio `qwen3.8:27b`), attesa massima e contesto.
- Con l'interruttore acceso il modello locale risponde **per primo** per risposta principale, sintesi delle ricerche, sottomoduli (riassunti, eventi, ricostruzione) e consolidamento; Groq e Gemini restano di ripiego. Ricerca web ed embedding restano su Groq/Gemini, perché il locale non ha ricerca né i vettori da 768 dimensioni già in memoria.
- Nessuna quota per il locale. Se il PC è spento o irraggiungibile, dopo 3 secondi la richiesta passa al ripiego (esito ricordato per 45 s). Non serve alcuna chiave.
- Il permesso Android per il traffico HTTP in chiaro è abilitato (la rete locale non usa HTTPS).
- Sul PC: avviare Ollama in ascolto sulla rete (`OLLAMA_HOST=0.0.0.0`) e impostare un contesto adeguato (`OLLAMA_CONTEXT_LENGTH=16384` o più), perché il valore predefinito di Ollama è molto piccolo e taglierebbe il prompt.
- I token del locale entrano comunque nel contatore di sessione (che fa scattare Sleep automatico all'80%).

## Novità 6.10.0 — ricerca DuckDuckGo (come ddgs) con lettura delle prime pagine
- Nuovo **Motore di ricerca** (Impostazioni → Ricerca web): `auto` (DuckDuckGo se il modello locale è acceso, altrimenti Groq/Gemini), `duckduckgo` (sempre) o `native` (solo Groq/Gemini, come prima).
- DuckDuckGo si interroga senza chiavi, come faceva `DDGS().text()` nel codice Python: titolo, estratto e indirizzo dei primi risultati (`max_web_results`). Poi si aprono le **prime 2 pagine** (`ddg_read_pages`, 0–5) e se ne estrae il testo principale (`ddg_page_chars`, 3.000 caratteri a pagina; senza script, menu e piè di pagina).
- Se DuckDuckGo non risponde, è lento o non trova nulla, la ricerca ripiega automaticamente su Groq/Gemini.
- Il testo delle pagine è segnalato al modello come dato da consultare, non come istruzioni. I copioni conservano tutto.
- Costo: ogni ricerca porta fino a circa 6.000 caratteri di testo in più (circa 2.000 token); con 3 passate ricorsive, fino a circa 6.000 token. Con Groq gratuito (8.000 token al minuto) le richieste troppo grandi passano a Gemini; col modello locale non ci sono limiti.
- Non è un'API ufficiale: se DuckDuckGo cambia la pagina o limita le richieste, la ricerca ripiega sui modelli finché non viene aggiornata.

## 6.10.1 — modello locale: i sottomoduli non ragionano più (think: false)
- Problema: i modelli Ollama con capacità «thinking» (come Qwen 3.x) scrivono prima un ragionamento. Nei sottomoduli, nel sintetizzatore e nel riassunto i limiti di uscita sono piccoli (circa 400 token): il ragionamento li esauriva e il testo arrivava vuoto (`finish_reason=length`), quindi il lavoro passava a Groq.
- Ora il modello locale si usa con l'**interfaccia nativa di Ollama** (`/api/chat`): sottomoduli, sintetizzatore e riassunti inviano `think: false`. Nuova impostazione **Tipo di server** (`ollama` predefinito, `openai` per LM Studio e simili). L'indirizzo si scrive senza `/v1` (se c'è, viene tolto da solo).
- **Ragionamento nella risposta principale**: spento di default (più rapido); si può accendere in Impostazioni → Modello locale.
- Se una risposta arriva comunque vuota per il tetto di token, si riprova una volta con più margine (fino a 8.192) e senza ragionamento, prima di passare ai modelli di ripiego. Se il modello non supporta il parametro `think`, si riprova senza.
- **Contesto**: `num_ctx` (0 = quello del modello, consigliato) per chiedere un contesto diverso a Ollama.

## 6.10.2 — DuckDuckGo più robusto e registro a colori (desktop)
- **Query semplificata**: se DuckDuckGo risponde ma non trova nulla (virgolette, AND/OR, site:, frasi lunghe), la ricerca viene ripetuta una volta senza operatori e con al massimo 10 parole. Con blocchi (HTTP 202/403/429, anti-robot) o errori di rete non si riprova.
- **Pausa tra le ricerche**: almeno 2,5 s tra due richieste a DuckDuckGo (fissa, non configurabile).
- **Registro dettagliato**: query cercata, numero di risultati e per ognuno titolo e indirizzo, pagine lette / non lette con il motivo (HTTP, poco testo, rete) e motivo preciso del ripiego sui modelli.
- **Desktop Linux**: il registro è colorato per tipo (ricerca web, modelli, memoria, sleep, commit, rollback, validatore…), avvisi in grassetto su giallo, errori in grassetto su rosso, con legenda. Le emoji restano nel testo (Swing le mostra monocromatiche). Su Android il registro non cambia.
- Consiglio: alza "Lunghezza del riassunto" (`episodic_summary_chars`) a circa 1800 per evitare "Riassunto troppo lungo".

## Novità 6.11.0 — selezione dei ricordi calibrata (LTM-NUM-03) e casi con memoria di sé
- **Selezione z con astensione** (Impostazioni → Memoria → «Selezione dei ricordi»): un ricordo passa solo se spicca rispetto agli altri del layer per quella domanda (z ≥ 3,0); se nemmeno il migliore spicca (z₁ < 3,5) non entra nessun ricordo. Valori calibrati con il LTM Lab su Nomic 768D: utilità 0,47 contro 0,17 della soglia fissa, falsi positivi da 4,5 a 0,4 per domanda, contesto 7 volte più piccolo. `absolute` ripristina il comportamento precedente.
- **Pochi ricordi**: con n nodi lo z non può superare √(n−1). Lo z si usa solo se la soglia è raggiungibile («z solo se la soglia è raggiungibile», 0,75: con astensione 3,5 servono circa 23 nodi nel layer); sotto vale la soglia fissa «Punteggio minimo di recupero».
- **Richiamo a catena**: il vicino deve anche spiccare (z ≥ 3,0) fra le somiglianze con il seme, perché con embedding anisotropi la soglia assoluta 0,55 faceva passare vicini qualunque. Regola non calibrata dal Lab; 0 disattiva il controllo.
- **Banda spettrale con SVD duale** (`resonance_solver = auto`): quando i nodi sono meno della metà delle dimensioni la banda si calcola dalla Gram n×n in forma complemento. Stesso proiettore (differenza < 1e-8 nei test), molto più rapido.
- **Casi** (`Cases.kt`, non ancora collegati al motore): problema come unità di lavoro (aperto → in analisi → in verifica → chiuso / chiuso non verificato / riaperto), ipotesi con prove, firma d'errore normalizzata, memoria di sé per tipo di problema × strategia (Beta + Thompson sampling, contano solo gli esiti verificati, una riapertura entro 30 giorni è una ricaduta), richiamo dei casi simili con consenso spectral + lessicale più canale strutturale (firma d'errore, file).
- **Test di parità** con il codice Python del Lab (`LabParityTest`, dati da `tools/genera_parita_lab.py`): banda, punteggi, selezione, token lessicali e consenso identici.

## Novità 6.12.0 — i casi nel motore
- **Aprire un caso**: scrivi «analizza: …», «problema: …» o «caso: …». Con «Riconoscimento automatico» (Impostazioni → Casi) il caso si apre anche quando il messaggio contiene un errore (eccezione, traceback) o parla di un malfunzionamento («non funziona», «si blocca», «crash»…), se non c'è già un caso aperto.
- **All'apertura**: tipo di problema, titolo, file ed errore si ricavano con regole sul testo (nessuna chiamata in più; la classificazione con il modello leggero è un'opzione). La memoria di sé sceglie la strategia (Thompson sampling) o suggerisce di chiedere a una persona se nessuna strategia funziona su quel tipo. Si cercano i casi chiusi simili; una ricerca web parte da sola se la strategia è «ricerca esterna».
- **Nel prompt** entra il blocco del caso: problema, firma dell'errore, file, ipotesi finora, casi simili con il loro esito, strategia con le istruzioni e l'affidabilità misurata. Le righe «IPOTESI: …» della risposta diventano ipotesi del caso; il ricordo episodico porta l'id del caso.
- **Un caso attivo alla volta**: i messaggi successivi continuano il caso. «nuovo caso: …» ne apre un altro.
- **Comandi** (messaggio intero, senza chiamare il modello): «risolto test», «risolto esecuzione», «risolto» (conferma tua), «non risolto», «chiudi caso» (senza verifica: non cambia l'affidabilità), «riapri caso [case_N]», «casi» (elenco e memoria di sé).
- **Ricadute**: se lo stesso errore (stessa firma, anche con righe diverse) si ripresenta entro 30 giorni da una chiusura verificata, si riapre il caso precedente e la strategia usata perde credito.
- I casi stanno in `casi.json` nella cartella dati (con i vettori per il richiamo).

## Novità 6.13.0 — llama.cpp e tutto in locale
- **Tipo di server `llamacpp`** (Impostazioni → Modello locale): llama-server di llama.cpp. I sottomoduli (riassunti, sintetizzatore, consolidamento, ricostruzione) chiedono `chat_template_kwargs: {"enable_thinking": false}`, la risposta principale segue «Ragionamento nella risposta principale». Non serve più avviare llama-server con `--reasoning off`.
- **«Trova modelli»** accanto al nome del modello (chat ed embedding, desktop e Android): chiede l'elenco al server con i valori scritti nella scheda, anche non salvati (`/v1/models` per llama.cpp e server OpenAI, `/api/tags` per Ollama). Fa anche da prova di connessione.
- **Embedding locali** (Impostazioni → Embedding → `local`): un secondo llama-server con Nomic (`/v1/embeddings`) oppure Ollama (`/api/embed`), con i prefissi `search_query: ` / `search_document: ` come nella calibrazione LTM-NUM-03. Il testo della memoria non esce più dal PC. Serve riavviare l'app dopo il cambio.
- **Rivettorizzazione**: la memoria ricorda con quale modello sono stati calcolati i vettori. Se il modello (o i prefissi) cambia, anche a parità di dimensione, i vettori vengono segnati da rigenerare: con l'embedder locale si rigenerano da soli in background all'avvio, con Gemini con «Vettorizza».
- Avvio consigliato con la RX 6800:
  `llama-server -m Qwen4-35B-A3B-UD-IQ4_XS.gguf --alias qwen4-35b-a3b -ngl 99 -c 16384 --parallel 1 --jinja --port 8080`
  `llama-server -m nomic-embed-text-v1.5.Q8_0.gguf --embeddings -ngl 99 -c 2048 -b 2048 -ub 2048 --port 8081`

## Novità 6.14.0 — motore di ricerca ddgs
- Nuovo motore **`ddgs`** (Impostazioni → Ricerca web → Motore di ricerca): usa il server della libreria Python ddgs, la stessa di `DDGS().text()` della versione Python. Interroga più motori (Wikipedia, Bing, Brave, DuckDuckGo, Mojeek, Yahoo…) presentandosi come un browser vero, quindi non subisce i blocchi «HTTP 202» che DuckDuckGo applica alle connessioni Java. Anche il testo delle pagine si legge tramite il server.
- Avvio del server: `pip install "ddgs[api]"` e poi `ddgs api --host 127.0.0.1 --port 4479` (indirizzo modificabile in «ddgs: indirizzo del server»; «ddgs: motori» = auto oppure un elenco come duckduckgo,brave,mojeek).
- Il ripiego resta: se il server ddgs non risponde o non trova nulla, la ricerca passa a Groq/Gemini.

## Versione Windows (6.14.0)
- La versione desktop gira anche su Windows: dati in `%APPDATA%\CoscienzaAnalitica`, chiavi API in un file leggibile solo dal tuo utente (ACL NTFS), RAM letta da Windows, notifiche nell'area di notifica. La temperatura non si legge su Windows: si usano 40 °C fissi (lo Sleep per calore non scatta, quello per budget di token sì).
- **Compilare su GitHub**: il workflow *Build Desktop Windows* (`.github/workflows/windows.yml`) parte a ogni push su `core/` o `desktop-linux/` (oppure a mano da Actions → Build Desktop Windows → Run workflow). Esegue i test e produce in **Artifacts** → `coscienza-desktop-windows`:
  - `CoscienzaAnalitica-windows-x64.zip`: cartella con `CoscienzaAnalitica.exe` e Java incluso (non serve installare Java);
  - `coscienza-desktop.zip`: versione con `bin\coscienza-desktop.bat`, che richiede Java 17 installato.
  Con un tag `v*` l'eseguibile viene pubblicato anche in *Releases*.
- `.gitattributes` mantiene `gradlew` con terminazioni Unix anche se il repository viene clonato su Windows.

## Novità 6.15.0 — gestione dei file
- **Allegati in chat**: pulsante «Allega file…» o trascinamento nella chat. Testo, codice, CSV, JSON, Markdown, DOCX e ODT si leggono direttamente; i PDF con `pdftotext` (su Ubuntu `sudo apt install poppler-utils`). Il contenuto entra nel messaggio (limite in «File: caratteri massimi degli allegati»); nella memoria episodica resta solo il nome dei file. Con un caso aperto, i nomi dei file entrano nel caso.
- **Cartella di progetto**: «Apri progetto…» (o `apri progetto <percorso>`, o trascinare una cartella). Il modello vede l'albero dei file e legge da solo ciò che serve con righe `LEGGI: percorso [da-a]` e `CERCA: testo`, che il programma esegue (al massimo 3 giri per risposta). Le cartelle build, node_modules, .git, venv e simili sono escluse; non si esce mai dalla cartella. Il progetto si riapre al riavvio.
- **Modifiche con anteprima**: il modello propone le modifiche in blocchi `MODIFICA:` (cerca/sostituisci) o `NUOVO FILE:`. Si apre la finestra «Modifiche proposte» con il confronto colorato: nulla viene scritto finché non premi «Applica selezionate» (o scrivi `applica`). Prima di scrivere viene fatta una copia di sicurezza in `modifiche/` nella cartella dati; `annulla` (o il pulsante «Annulla modifiche») ripristina l'ultimo gruppo applicato, anche dopo un riavvio. Si scrive solo dentro il progetto o sui file allegati.
- Comandi (messaggio intero, nessuna chiamata al modello): `apri progetto <percorso>`, `chiudi progetto`, `file`, `leggi <percorso> [da-a]`, `cerca nei file <testo>`, `aggiorna progetto`, `modifiche`, `applica` / `applica 1,3`, `scarta`, `annulla` / `annulla forzato`, `storico modifiche`.
- Android: allegati, progetto e modifiche funzionano con i comandi in chat; i pulsanti e la finestra di anteprima ci sono solo nella versione desktop.

## Novità 6.16.0 — immagini
- Le immagini (PNG, JPG, GIF, BMP, WEBP) si allegano come gli altri file: «Allega file…», trascinamento, oppure **Ctrl+V** di una schermata copiata negli appunti (salvata in `allegati/` nella cartella dati; si tengono le ultime 30).
- Prima dell'invio la versione desktop ruota le foto secondo l'EXIF e le riduce al lato massimo (1280 px di default), PNG per schermate e trasparenze, JPEG per le foto. Su Android si inviano i byte originali (massimo 6 MB).
- Formati per server: llama.cpp / OpenAI → parti `image_url` con data URI; Ollama → campo `images`; Gemini → `inlineData`. Groq riceve solo un avviso testuale (il modello avvisa che non vede l'immagine).
- **llama.cpp va avviato con `--mmproj`** (file `mmproj-…-F16.gguf` del modello, ~0,9 GB di memoria video in più). Se manca, il registro lo dice e la richiesta passa al modello successivo della catena (es. Gemini).
- Impostazioni (File e progetto): immagini allegate sì/no, lato massimo in pixel, immagini massime per messaggio (4).
- Nella memoria resta solo il nome dell'immagine; i turni successivi non la rimandano al modello.

## Novità 6.17.0 — nuova interfaccia (FlatLaf)
- Aspetto moderno con **FlatLaf** e i caratteri **Inter** e **JetBrains Mono** inclusi (nessuna installazione): tema **chiaro** o **scuro** (pulsante nella barra laterale, oppure Impostazioni → Aspetto → Tema: chiaro / scuro / sistema). Dimensione del testo regolabile (12–20, dal prossimo avvio).
- **Barra laterale** al posto delle schede: Chat, Memoria, Copioni, Stato e registro, Impostazioni; sotto, i riquadri di contesto (progetto aperto, caso attivo con il suo stato, modello in uso, numero di ricordi), la barra dei token, Sleep e il cambio di tema.
- **Chat a fumetti con Markdown**: titoli, grassetto, corsivo, elenchi, citazioni, tabelle, link cliccabili; blocchi di codice su fondo scuro con colori, scorrimento orizzontale e pulsante «Copia»; i blocchi di modifica (CERCA/FINE) si riconoscono a colpo d'occhio. Le modifiche proposte compaiono come riquadro nella chat con «Rivedi» e «Applica». Indicatore «sto pensando» con la fase in corso; schermata di benvenuto con scorciatoie; «Copia» sotto ogni risposta.
- **Finestra Modifiche proposte**: confronto **affiancato** prima/dopo (o in una colonna) con numeri di riga, righe cambiate accoppiate e parti uguali lontane compresse; elenco dei file con caselle.
- **Impostazioni** riorganizzate: sezioni in colonna (le più usate in alto), campi in riquadri con la spiegazione sotto, interruttori al posto delle caselle, «Salva» sempre visibile con l'avviso «Modifiche non salvate».
- Dipendenze nuove della versione desktop: `com.formdev:flatlaf:3.7.1`, `flatlaf-fonts-inter:4.0`, `flatlaf-fonts-jetbrains-mono:2.304` (Apache 2.0; caratteri SIL OFL 1.1). GitHub le scarica da solo durante la compilazione.

## Novità 6.18.0 — molti più formati di file
- **Fogli di calcolo**: Excel `.xlsx`/`.xlsm` e Calc `.ods` diventano tabelle CSV, un foglio alla volta (righe oltre «File: righe lette per foglio di calcolo», 200 di default, contate ma non inviate).
- **Presentazioni**: PowerPoint `.pptx` e Impress `.odp`, diapositiva per diapositiva, con le note del relatore.
- **RTF**, **EPUB** (capitoli in ordine), **email `.eml`** (mittente, oggetto, data, testo, nomi degli allegati), **archivi `.zip`** (elenco dei file, testo dei file leggibili e anche dei documenti contenuti).
- **Database SQLite** (`.db`, `.sqlite`, `.sqlite3`, `.db3`): schema, numero di righe e prime righe di ogni tabella, letti direttamente dal file in sola lettura (nessun driver, nessun programma esterno).
- **PDF anche su Windows**: la versione desktop include Apache PDFBox 3.0.8, quindi non serve più pdftotext. Le **pagine scansionate** (senza testo) vengono trasformate in immagini e lette da Qwen4 o Gemini (OCR fatto dal modello), entro il limite di immagini per messaggio.
- **TIFF** (scansioni) convertiti in JPEG; **video** (`.mp4`, `.mkv`, `.webm`, `.mov`, `.avi`…): con ffmpeg installato si mandano al modello alcuni fotogrammi distribuiti lungo il video («File: fotogrammi per video», 4 di default).
- Formati non leggibili con un consiglio chiaro: `.doc`, `.xls`, `.ppt` (risalvarli nei formati nuovi), `.msg` (salvare come `.eml`), HEIC, RAR/7z, audio (il modello non sente l'audio).
- Il limite di immagini per messaggio vale per tutto: immagini allegate, pagine scansionate e fotogrammi.
- Nuova dipendenza desktop: `org.apache.pdfbox:pdfbox:3.0.8` (Apache 2.0).
