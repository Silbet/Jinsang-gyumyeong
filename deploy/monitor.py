"""Run every 30 seconds from an independent monitor. Exit 2 requests an alert."""
import http.client
import json
import os
import ssl
import sys
import time


def check(domain):
    connection = http.client.HTTPSConnection(domain, timeout=6, context=ssl.create_default_context())
    try:
        connection.connect()
        expires = ssl.cert_time_to_seconds(connection.sock.getpeercert()["notAfter"])
        connection.request("GET", "/api/v1/health")
        response = connection.getresponse()
        if response.status != 200 or json.loads(response.read(4096)) != {"status": "UP", "database": "UP"}:
            raise ValueError("unhealthy")
        return expires - time.time() > 14 * 86400
    finally:
        connection.close()


def monitor(domain, probe=check, delay=time.sleep):
    for attempt in range(3):
        try:
            if probe(domain):
                return 0
            print("TLS certificate expires within 14 days", file=sys.stderr)
            return 2
        except (OSError, ValueError, http.client.HTTPException):
            if attempt < 2:
                delay(30)
    print("HTTPS or database health check failed three times", file=sys.stderr)
    return 2


if __name__ == "__main__":
    raise SystemExit(monitor(os.environ["JG_DOMAIN"]))
