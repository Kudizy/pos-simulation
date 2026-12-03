# Pont d'impression Android – contrat v1

La caisse (page web) parle à l'application Android Kudizy POS par l'objet `window.KudizyPrint`.
Il n'existe que dans l'application, et seulement pour les pages autorisées
(`https://appassets.androidplatform.net` et `https://kudizy.github.io` pour l'instant ;
voir `WebConfig.kt`).

Les échanges sont **asynchrones** : la page ne se fige jamais pendant une recherche ou une impression.

## Utilisation côté caisse

Copier ce petit adaptateur (il transforme chaque appel en `Promise`) :

```js
const pont = (() => {
  const natif = window.KudizyPrint;
  if (!natif) return null; // pas dans l'application Android (PC : Print Connector)
  let suivant = 0;
  const enAttente = new Map();
  const ecouteurs = [];
  natif.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.event) { ecouteurs.forEach((f) => f(m)); return; }
    enAttente.get(m.id)?.(m);
    enAttente.delete(m.id);
  };
  return {
    call(method, params) {
      const id = ++suivant;
      return new Promise((r) => {
        enAttente.set(id, r);
        natif.postMessage(JSON.stringify({ id, method, params: params || {} }));
      });
    },
    onEvent(f) { ecouteurs.push(f); },
  };
})();

const r = await pont.call("print", ticket);
if (!r.ok) afficherErreur(r.message); // message prêt à afficher au commerçant
```

## Format des messages

| Sens | Forme |
|---|---|
| Requête | `{ id, method, params }` |
| Réponse OK | `{ id, ok: true, ...résultat }` |
| Réponse en erreur | `{ id, ok: false, error: "CODE", message: "texte en français" }` |
| Événement (sans requête) | `{ event: "status", state: "CODE", message }` : l'état de l'imprimante a changé. Envoyé dès le changement : hors impression, l'app interroge l'imprimante Bluetooth toutes les 2 s (capot, papier, liaison) et retente une imprimante injoignable toutes les 5 s ; les imprimantes réseau ne sont pas surveillées. Quand le Bluetooth est activé ou coupé, l'événement contient en plus `bluetooth` et `printer` (mêmes champs que la réponse de `status`). |

## Méthodes

| Méthode | `params` | Résultat si `ok` |
|---|---|---|
| `status` | – | `{ state, message, bluetooth: { available, enabled, permission }, printer: { name, address, transport, codepage, codepage_number } \| null }`. Se connecte à l'imprimante pour vérifier son état. |
| `requestPermission` | – | `{ granted }`. Affiche la demande d'autorisation Bluetooth d'Android. |
| `enableBluetooth` | – | `{ enabled }`. Affiche la demande d'activation du Bluetooth. |
| `listPrinters` | `{ discover: bool }` | `{ paired: [{ name, address, transport }], found: [...] }` (`transport` : `"bt"` ou `"ble"`, à renvoyer tel quel à `selectPrinter`). `discover: true` cherche aussi les appareils à proximité (environ 12 s). |
| `selectPrinter` | `{ address, transport: "bt" \| "ble" \| "tcp", name?, codepage?, codepage_number? }` | Même résultat que `status`. En `"bt"`, appaire l'imprimante si besoin (Android affiche sa fenêtre d'appairage) ; une imprimante double mode qui refuse l'appairage est enregistrée en `"ble"`. Enregistre l'imprimante, puis teste la connexion. |
| `print` | le ticket (voir plus bas) | `{ job_id, duplicate }` |

`transport: "ble"` : imprimante Bluetooth Low Energy, sans appairage. Plus lente ; papier et capot détectés seulement si l'imprimante répond en BLE.
`transport: "tcp"` : `address` = `hôte:port` (imprimante réseau, ou simulateur Docker depuis l'émulateur : `10.0.2.2:9100`).
`codepage` : `PC858` (par défaut), `PC850` ou `WPC1252`. `codepage_number` : numéro `ESC t`, qui varie selon la marque.

## Codes d'état / d'erreur

| Code | Signification |
|---|---|
| `READY` | Imprimante choisie, joignable, prête |
| `OFFLINE` | Éteinte, hors de portée ou injoignable |
| `NOT_FOUND` | N'est plus appairée, ou appairage refusé |
| `PAPER_OUT` | Plus de papier |
| `COVER_OPEN` | Capot ouvert |
| `BT_OFF` | Bluetooth désactivé |
| `PERMISSION_DENIED` | Autorisation Bluetooth refusée |
| `NO_PRINTER` | Aucune imprimante choisie |
| `PRINT_FAILED` | L'envoi a échoué en cours de route : proposer « Réessayer » |
| `INVALID_TICKET` | Ticket mal formé : rien n'est imprimé |
| `INVALID_REQUEST` | Méthode inconnue ou paramètres invalides |

`PAPER_OUT` et `COVER_OPEN` ne sont détectés que si l'imprimante répond aux requêtes d'état ESC/POS (`DLE EOT`). Sinon, l'impression est tentée quand même.

## Ticket

C'est le même format que le Print Connector Windows. La caisse met le ticket en forme, et l'application l'imprime tel quel.

```json
{
  "job_id": "vente-2026-000123",
  "width_mm": 80,
  "blocks": [
    { "type": "text", "text": "LES COCOTIERS", "align": "center", "bold": true, "size": 2 },
    { "type": "row", "left": "Riz parfumé 5 kg", "right": "5 500 A", "bold": false },
    { "type": "separator" },
    { "type": "feed", "lines": 1 },
    { "type": "qr", "data": "https://…", "size_mm": 25 },
    { "type": "cut" }
  ]
}
```

- 80 mm = **48 colonnes** (58 mm = 32). `size: 2` divise la largeur par deux (24 colonnes). Le texte trop long passe à la ligne et ne déborde jamais.
- `row` : la partie droite est prioritaire ; la partie gauche est coupée si la ligne est trop longue.

## Règles d'impression

- Une seule file : les tickets sortent **un par un, dans l'ordre** d'envoi.
- **Même `job_id`** envoyé deux fois (double appui, nouvel essai) : **un seul ticket** sort. La deuxième réponse a `duplicate: true`.
- Après un **échec**, renvoyer le même `job_id` imprime bien le ticket, puisque rien n'est sorti.
- **Réimpression volontaire** (depuis l'historique) : utiliser un **nouveau `job_id`**.
- L'imprimante choisie est mémorisée, même après un redémarrage. Si elle a été éteinte puis rallumée, le ticket suivant passe sans rien relancer.
