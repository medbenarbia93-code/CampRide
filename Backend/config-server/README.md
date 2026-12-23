# config-server

Port 8888. Sert aux services la configuration partagée de `Backend/config-repo` (profil `native`) : `application.yml` pour tous, `<service>.yml` pour un seul service.

Chaque service métier l'importe au démarrage (`spring.config.import`, adresse dans `CONFIG_SERVER_URI`, ou `CONFIG_SERVER_URL` pour Communication). L'import est facultatif : sans Config Server, un service démarre avec sa configuration locale. Une valeur servie ici l'emporte sur le fichier du service, une variable d'environnement l'emporte sur les deux. Aucun secret dans `config-repo`.

Vérifier : `curl http://localhost:8888/booking-service/default` (18888 dans `deploy/demo`).
