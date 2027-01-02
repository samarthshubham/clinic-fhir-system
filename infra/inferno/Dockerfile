FROM ruby:3.3.14-slim

RUN apt-get update \
    && apt-get install -y --no-install-recommends build-essential libsqlite3-dev pkg-config \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /opt/inferno
ENV APP_ENV=production

COPY Gemfile* ./
RUN bundle config set --local deployment true && bundle install

COPY config.ru worker.rb ./
COPY config/ config/
COPY lib/ lib/
RUN mkdir data

CMD ["bundle", "exec", "puma", "-b", "tcp://0.0.0.0:4567"]
