# Coscienza Analitica — versione desktop Linux

Stesso nucleo dell'app Android (cartella `core/`), con interfaccia Swing. È un progetto Gradle **indipendente**: non tocca la build Android.

## Compilare
Servono **JDK 17 o superiore** e la connessione a internet (Gradle scarica Kotlin e le librerie al primo avvio). Dalla radice del progetto:

    bash desktop-linux/build.sh

(equivale a `bash gradlew -p desktop-linux installDist`). Il risultato è in `desktop-linux/build/install/coscienza-desktop/`.

## Avviare

    desktop-linux/coscienza.sh                 # dati in ~/.local/share/coscienza-analitica
    desktop-linux/coscienza.sh /percorso/dati  # oppure una cartella a scelta (o variabile COSCIENZA_DIR)

## Schede
- **Chat**: Invio per inviare, Maiusc+Invio per andare a capo; «Sleep» consolida la memoria e svuota la chat.
- **Memoria**: nodi per livello, testo intero, elimina, svuota, vettorizza, esporta/importa JSON (anche quello della versione Python).
- **Copioni**: il testo integrale delle risposte.
- **Stato**: quote e statistiche dei modelli, catene, transazioni, registro del nucleo.
- **Impostazioni**: tutti i parametri dell'app Android, le chiavi API e il **Modello locale (Ollama)**.

## Differenze rispetto ad Android
- **Chiavi**: file `chiavi.json` con permessi 600 nella cartella dati, **non cifrato** (Linux non ha il Keystore). In alternativa `GEMINI_API_KEY` e `GROQ_API_KEY` come variabili d'ambiente, che hanno la precedenza.
- **Sensori**: temperatura dalle zone termiche (`/sys/class/thermal`), CPU e RAM da `/proc`, batteria se presente. Poiché un PC lavora a 45–70 °C, nella configurazione nuova i limiti termici sono 85 °C (Sleep automatico), baseline 45 °C e escalation 90 °C; sul telefono sono 40/25/43 °C.
- **Pensieri spontanei (DMN)**: solo a finestra aperta (su Android c'è anche il lavoro in background); se la finestra non è attiva usa `notify-send` per avvisare.
- **Licenza**: nessun controllo.
- **Configurazione e memoria** sono separate da quelle del telefono; per portare la memoria usa Esporta/Importa.

## Con Ollama sullo stesso PC
In Impostazioni → Modello locale: attiva l'interruttore, indirizzo `http://127.0.0.1:11434/v1`, nome del modello come in `ollama list`. Imposta `OLLAMA_CONTEXT_LENGTH=16384` o più per Ollama.
