# Pinned to the Vector that superfly/fly-log-shipper ships, on purpose. Vector moved its NATS
# source to the async_nats client in 0.33 (vectordotdev/vector#18165), and Fly's log stream
# answers that client with "authorization violation" for the same org and read-only token that
# 0.29 is accepted with (documentation/logging.md has the measurement). Before raising this pin,
# deploy the newer image once and check that the NATS source connects.
FROM timberio/vector:0.29.1-debian
COPY vector.toml /etc/vector/vector.toml
ENTRYPOINT ["vector", "--config", "/etc/vector/vector.toml"]
