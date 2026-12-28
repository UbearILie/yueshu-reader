# YueShu Reader (Lecteur)

| Langue | Doc |
| --- | --- |
| [简体中文](README.md) | Chinois |
| [English](README_en.md) | Anglais |
| [Español](README_es.md) | Espagnol |
| [日本語](README_ja.md) | Japonais |
| [한국어](README_ko.md) | Coréen |
| [Français](README_fr.md) | Document actuel |

Un lecteur multi-format qui privilégie le local, implémenté indépendamment sur trois plateformes à partir d'une conception commune :

| Plateforme | Stack | Répertoire | Version |
| --- | --- | --- | --- |
| Android | Kotlin + Jetpack Compose + Room | `android/` | v3.2.0 |
| Windows desktop (64 bits) | Electron + JS natif | `desktop/` | v3.2.0 |
| Windows desktop (32 bits) | Identique, installateur séparé | `desktop/` | v3.2.0 (32 bits) |
| Web portable | Identique, branche séparée | `web/` | v1.9.4 (plus développé) |

Les deux versions desktop partagent le même code et ont les mêmes fonctionnalités ; seule l'architecture d'exécution diffère. Elles utilisent **des AppId et répertoires d'installation distincts : les deux peuvent être installés et mis à jour en parallèle**.

Prend en charge EPUB (analyseur maison), PDF, TXT, MD ; bibliothèque / listes de livres (un livre peut appartenir à plusieurs listes, avec couverture / note / ordre manuel) / favoris / notes / sommaire, six fonds de lecture, abonnements RSS avec collections multi-catégories (couverture / note / ordre ; manuel / ouvrir et actualiser / quotidien planifié), traduction IA, lecture à voix haute, rappels d'étude et badges de lecture.

## Téléchargement

Les installateurs sont sur la page [Releases](https://github.com/UbearILie/yueshu-reader/releases) :

- `YueShuReader-Desktop-v3.2.0-Setup.exe` : installateur Windows (64 bits, recommandé)
- `YueShuReader-Desktop-v3.2.0-Setup-x86.exe` : installateur Windows (32 bits, pour systèmes 32 bits ou machines anciennes ; coexiste avec la version 64 bits)
- `YueShuReader-Android-v3.2.0.apk` : installateur Android
- `YueShuReader-Web-v1.9.4-portable.zip` : version web portable (plus développée), dézippez et ouvrez avec Chrome / Edge

> Les deux versions desktop s'installent dans des répertoires différents (« YueShu Reader » et « YueShu Reader 32位 ») : elles ne se remplacent pas et gardent des données séparées. Si vous ne connaissez pas l'architecture du système, installez la version 32 bits — elle fonctionne aussi sur Windows 64 bits.

## Structure des répertoires

```
android/   Projet Gradle (app/src contient tout le code Kotlin et les ressources)
desktop/   Processus principal Electron + couche de rendu (src/ avec index.html / js / res / vendor)
web/       Rendu portable et script de lancement, avec son CSP et sa logique d'injection propres
```

Les trois plateformes partagent la même approche d'analyse, avec des interactions refaites pour chacune. Android et desktop adoptent le style Metro Windows Phone 8/10 : grands titres Pivot (Bibliothèque / Abonnements / Réglages), tuiles dynamiques pleine image avec couvertures et visuels d'articles (Flip / Cycle, activable dans les réglages), angles droits, sans ombre et une seule couleur d'accent parmi la palette WP de 20 couleurs ; le desktop ajoute une palette de commandes et la lecture focalisée.

## Compilation

**Android** : JDK 17, Android SDK (minSdk 26 / targetSdk 35), Gradle 8.9. Copiez `android/local.properties.example` vers `android/local.properties` et renseignez `sdk.dir`, ou utilisez la variable d'environnement `ANDROID_HOME`, puis lancez `./gradlew assembleRelease`. Le dépôt utilise un miroir Maven de Tencent Cloud pour accélérer les dépendances.

**Desktop / Web** : Electron 33 ; lancez `npm install` dans `desktop/`. Le desktop nécessite Windows (barre des tâches, démarrage automatique, protocole `app://local`).

## Signature et identifiants (important)

La configuration de signature release est dans `android/app/build.gradle.kts`. Le keystore `android/keystore/reader.jks` n'est **pas** dans le dépôt et est conservé localement ; le mot de passe a aussi été retiré du script et se lit depuis les variables d'environnement ou `android/local.properties` (voir `android/local.properties.example`). Sans le fichier keystore, le mot de passe seul ne peut pas produire un APK remplaçant une installation existante.

> Pour compiler une release vous-même, fournissez votre propre keystore et définissez les variables d'environnement `READER_STORE_PASSWORD` / `READER_KEY_PASSWORD`, ou écrivez `reader.storePassword` / `reader.keyPassword` dans `android/local.properties`. Les APK existants sont signés avec la même clé ; la changer empêcherait les utilisateurs de mettre à jour par-dessus l'installation actuelle.

## Données

Les données utilisateur (fichiers de livres, couvertures, `library.json`, favoris, notes, articles RSS, caches de traduction et de lecture) résident dans le répertoire de données de chaque plateforme et ne sont **jamais** versionnées. La structure de premier niveau de `library.json` sur desktop reste stable ; les nouvelles préférences vont dans localStorage / un stockage léger séparé.

## Autres

- Les flux préconfigurés sont simplement un ensemble d'URL RSS / Atom publiques, sans comptes, clés ni données de comportement utilisateur.
- Les paquets de distribution (APK / installateurs Windows / zip web portable) sont des pièces jointes de Release ou conservés localement, et ne sont pas écrits dans l'historique Git.
- Ce dépôt contient uniquement le code source et la configuration de compilation — aucune proposition de design, aucun journal de travail ni document interne.

## Licence

MIT
