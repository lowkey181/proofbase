# E-03 / E-11：Elasticsearch 8.x + IK 中文分词器，版本保持一致。
FROM docker.elastic.co/elasticsearch/elasticsearch:8.17.0

ARG IK_VERSION=8.17.0

RUN bin/elasticsearch-plugin install --batch "https://get.infini.cloud/elasticsearch/analysis-ik/${IK_VERSION}" \
    && chown -R elasticsearch:root /usr/share/elasticsearch/plugins /usr/share/elasticsearch/config
