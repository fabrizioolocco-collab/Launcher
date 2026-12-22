# ToDo di MinimaLauncher per Claude

Server MCP personale: Claude elenca, crea, modifica, completa e cancella i ToDo del telefono.
Nessuna dipendenza, un solo file di dati.

- `/mcp`: per Claude (MCP su HTTP, accesso OAuth con la password scritta sulla pagina del server)
- `/sync`: per il launcher (`Authorization: Bearer <PASSWORD>`)
- `/`: pagina di stato, senza dati personali

Variabile obbligatoria: `PASSWORD` (almeno 16 caratteri). I dati stanno nel volume di Railway
(`RAILWAY_VOLUME_MOUNT_PATH`), altrove in `DATA_DIR`. Cambiare la password scollega Claude e il telefono.

## Railway

1. New Project → GitHub Repository → questo repository.
2. Servizio → Settings → Root Directory: `/server`; Watch Paths: `/server/**`.
3. Variables: `PASSWORD`.
4. Volume collegato al servizio, mount path `/data`.
5. Settings → Networking → Generate Domain (porta 8080, se richiesta).
6. Deploy: aprendo l'indirizzo si vede lo stato.

Claude: connettore personalizzato con indirizzo `https://<dominio>/mcp`.
Launcher: ToDo → menu → Claude, con `https://<dominio>` e la password.

Test: `npm test`.
