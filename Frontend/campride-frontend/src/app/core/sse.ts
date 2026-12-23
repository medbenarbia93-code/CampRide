export function lireBloc(bloc: string): { event: string; data: string } | null {
  let event = 'message';
  const data: string[] = [];
  for (const ligne of bloc.split(/\r?\n/)) {
    if (ligne.startsWith('event:')) {
      event = ligne.slice(6).trim();
    } else if (ligne.startsWith('data:')) {
      data.push(ligne.slice(5).replace(/^ /, ''));
    }
  }
  return data.length ? { event, data: data.join('\n') } : null;
}

/**
 * Server-sent events over fetch, because EventSource cannot send the Bearer token. Reconnects after a failure.
 * Returns the function that closes the stream.
 */
export function ecouterFlux<T>(
  url: string,
  jeton: () => Promise<string | null>,
  recevoir: (valeur: T) => void,
): () => void {
  const arret = new AbortController();
  const boucle = async () => {
    while (!arret.signal.aborted) {
      try {
        const token = await jeton();
        if (!token) {
          return;
        }
        const reponse = await fetch(url, {
          headers: { Authorization: `Bearer ${token}`, Accept: 'text/event-stream' },
          signal: arret.signal,
        });
        if (reponse.status === 401 || reponse.status === 403) {
          return;
        }
        if (!reponse.ok || !reponse.body) {
          throw new Error(`HTTP ${reponse.status}`);
        }
        const lecteur = reponse.body.getReader();
        const decodeur = new TextDecoder();
        let tampon = '';
        for (;;) {
          const { value, done } = await lecteur.read();
          if (done) {
            break;
          }
          tampon += decodeur.decode(value, { stream: true });
          const blocs = tampon.split(/\r?\n\r?\n/);
          tampon = blocs.pop() ?? '';
          for (const bloc of blocs) {
            const evenement = lireBloc(bloc);
            if (evenement?.event === 'notification') {
              recevoir(JSON.parse(evenement.data) as T);
            }
          }
        }
      } catch {
        if (arret.signal.aborted) {
          return;
        }
      }
      await new Promise((suite) => setTimeout(suite, 5000));
    }
  };
  void boucle();
  return () => arret.abort();
}
