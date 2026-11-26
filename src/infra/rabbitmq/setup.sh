#!/bin/sh
set -eu
API="http://rabbitmq:15672/api"
AUTH="${RABBITMQ_USER}:${RABBITMQ_PASSWORD}"
put() { curl -fsS -u "$AUTH" -H 'content-type: application/json' -X PUT "$API/$1" -d "$2" > /dev/null; echo "ok PUT $1"; }
post() { curl -fsS -u "$AUTH" -H 'content-type: application/json' -X POST "$API/$1" -d "$2" > /dev/null; echo "ok POST $1"; }

until curl -fsS -u "$AUTH" "$API/overview" > /dev/null 2>&1; do echo "waiting for the management API"; sleep 2; done

put exchanges/%2F/site.events '{"type":"topic","durable":true,"auto_delete":false}'
put exchanges/%2F/notification.site-events.dlx '{"type":"direct","durable":true,"auto_delete":false}'
put queues/%2F/notification.site-events.dlq '{"durable":true,"auto_delete":false}'
put queues/%2F/notification.site-events '{"durable":true,"auto_delete":false,"arguments":{"x-dead-letter-exchange":"notification.site-events.dlx","x-dead-letter-routing-key":"notification.site-events"}}'
post bindings/%2F/e/site.events/q/notification.site-events '{"routing_key":"site.#"}'
post bindings/%2F/e/notification.site-events.dlx/q/notification.site-events.dlq '{"routing_key":"notification.site-events"}'
