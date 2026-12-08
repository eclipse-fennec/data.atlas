# Fennec Data Atlas - User Guide

Fennec Data Atlas serves EMF model instances (`EObject`s) over REST. One
instance is described entirely by an **EMF configuration model**
(`DataAtlasConfiguration`): which data inputs provide objects, which DataSets
are published, and which services expose them. The configuration is the single
source of truth — there are no per-endpoint configuration files to maintain,
and changes to the configuration reach a running instance without a restart.

It is the counterpart to the
[Fennec Model Atlas](https://github.com/eclipse-fennec/model.atlas): the Model
Atlas manages schemas (`EPackage`, `EClass`), the Data Atlas manages the
instances of those schemas.

## Table of Contents

- [Getting Started](#getting-started)
  - [Running with Docker](#running-with-docker)
  - [Trying the Example](#trying-the-example)
  - [Building from Source](#building-from-source)
- [Core Concepts](#core-concepts)
  - [The Configuration Model](#the-configuration-model)
  - [Data Inputs](#data-inputs)
  - [DataSets and Queries](#datasets-and-queries)
  - [Data Services](#data-services)
  - [Configuration Sources: File vs. Model Atlas](#configuration-sources-file-vs-model-atlas)
- [The REST Endpoints](#the-rest-endpoints)
  - [URL Layout](#url-layout)
  - [Pagination](#pagination)
  - [Bound Query Parameters](#bound-query-parameters)
  - [Content Negotiation](#content-negotiation)
  - [Export Formats: Deciding What a DataSet Serves](#export-formats-deciding-what-a-dataset-serves)
  - [Error Handling](#error-handling)
  - [OpenAPI Document](#openapi-document)
- [Writing a Configuration](#writing-a-configuration)
  - [Minimal Example: File Input over REST](#minimal-example-file-input-over-rest)
  - [Relational Data: JPA Input](#relational-data-jpa-input)
  - [PostgreSQL End to End](#postgresql-end-to-end)
  - [Data Sources: Bound or Materialized](#data-sources-bound-or-materialized)
  - [MongoDB Input](#mongodb-input)
  - [Query-Defined DataSets with Parameters](#query-defined-datasets-with-parameters)
  - [Transforming Data: QVT-O over a Bridge](#transforming-data-qvt-o-over-a-bridge)
  - [Serving GeoJSON](#serving-geojson)
  - [Serving OData](#serving-odata)
  - [Serving OGC API Features](#serving-ogc-api-features)
  - [Referencing Schemas](#referencing-schemas)
- [Configuration Lifecycle](#configuration-lifecycle)
  - [File Mode: Watching the Configuration File](#file-mode-watching-the-configuration-file)
  - [Model Atlas Mode: Staged Updates](#model-atlas-mode-staged-updates)
  - [Failure Semantics](#failure-semantics)
- [Publishing to a DCAT Portal](#publishing-to-a-dcat-portal)
  - [Declaring a Publication](#declaring-a-publication)
  - [Connecting the Portal](#connecting-the-portal)
  - [What Reaches the Portal](#what-reaches-the-portal)
  - [Robustness and Observability](#robustness-and-observability)
- [Configuration Reference](#configuration-reference)
- [Further Reading](#further-reading)

---

## Getting Started

### Running with Docker

Data Atlas is available as Docker images in two variants that differ only in
**where the configuration comes from**:

| Variant | Image Tag | Configuration source |
|---------|-----------|----------------------|
| **File** | `eclipsefennec/data.atlas:file-snapshot` | A `DataAtlasConfiguration` XMI file on the file system |
| **Model Atlas** | `eclipsefennec/data.atlas:atlas-snapshot` | Retrieved from a [Model Atlas](https://github.com/eclipse-fennec/model.atlas) registry |

Both are also available on GHCR as `ghcr.io/eclipse-fennec/data.atlas`.

#### File variant (standalone)

**The images carry no models, configuration or data.** Nothing in a Data Atlas
relies on files being present out of the box — everything it serves is mounted
in, or (in atlas mode) deposited in the Model Atlas. Started without a mount, an
instance comes up **unconfigured**: it publishes nothing, logs that no
configuration is there, and keeps watching the location, so mounting one later
brings it up without a restart.

`/opt/dataatlas/runtime/data` is the directory `DATA_ATLAS_CONFIG_URI` defaults
into (`<data>/dataatlas.xmi`), and relative hrefs in the configuration resolve
against it — so mount the folder that holds the configuration *together with*
the `.ecore` and data files it references:

```bash
docker run -d -p 8080:8080 \
  -v /path/to/config:/opt/dataatlas/runtime/data \
  eclipsefennec/data.atlas:file-snapshot
```

To keep the configuration elsewhere, point the variable at it:

```bash
docker run -d -p 8080:8080 \
  -v /path/to/config:/dataatlas-config \
  -e DATA_ATLAS_CONFIG_URI=/dataatlas-config/myatlas.xmi \
  eclipsefennec/data.atlas:file-snapshot
```

#### Model Atlas variant (with Docker Compose)

The Model Atlas variant needs a running Model Atlas holding the configuration.
The provided compose file starts the full stack — one Model Atlas, a one-shot
seeder that uploads the example schemas and configuration, and both Data Atlas
variants side by side serving the same example (with the example mounted into
them, since the images carry nothing):

```bash
docker compose -f docker/dockercompose/docker-compose-atlas.yml up -d
```

| Service | URL |
|---------|-----|
| Model Atlas | http://localhost:8080/atlas/rest |
| Data Atlas (file mode) | http://localhost:8081/rest/example/persons |
| Data Atlas (Model Atlas mode) | http://localhost:8082/rest/example/persons |

Both Data Atlas instances answer identically — the config-source mode is
invisible to clients. Note what each mode needs from the file system: in file
mode the configuration, schemas and data are mounted; in atlas mode the
configuration and schemas come from the Model Atlas and only the example's
*data* file is mounted. A configuration whose inputs are all databases needs no
mount at all — the PostgreSQL setup below is exactly that case. See the
[compose README](../docker/dockercompose/README.md) for how the Model Atlas
side is assembled (scope, registry, seeding).

### Trying the Example

The repository ships an example under
`org.eclipse.fennec.data.atlas.configuration.model/example/` — a configuration,
a `person.ecore` and three persons as XMI. Mount that folder:

```bash
docker run -d -p 8080:8080 \
  -v "$PWD/org.eclipse.fennec.data.atlas.configuration.model/example:/opt/dataatlas/runtime/data" \
  eclipsefennec/data.atlas:file-snapshot
```

```bash
# List the example persons (JSON)
curl http://localhost:8080/rest/example/persons

# A single person by id
curl http://localhost:8080/rest/example/persons/p1

# The same as XMI
curl -H "Accept: application/xml" http://localhost:8080/rest/example/persons

# Paginated
curl "http://localhost:8080/rest/example/persons?offset=1&limit=2"
```

### Building from Source

Bnd/Bndtools OSGi workspace built with Gradle, Java 21:

```bash
# Build the project
./gradlew build

# Export the runtime JARs for a variant
./gradlew :org.eclipse.fennec.data.atlas.runtime:export.dataatlas.runtime_docker
./gradlew :org.eclipse.fennec.data.atlas.runtime:export.dataatlas.runtime_docker_atlas

# Prepare and build the Docker images
./gradlew :docker:dataatlas:prepareDocker :docker:dataatlas-atlas:prepareDocker
docker build -t eclipsefennec/data.atlas:file-snapshot docker/dataatlas/
docker build -t eclipsefennec/data.atlas:atlas-snapshot docker/dataatlas-atlas/
```

---

## Core Concepts

### The Configuration Model

A `DataAtlasConfiguration` describes **exactly one Data Atlas instance**.
Multiple instances can run side by side (e.g. to spread load); each is fed its
own configuration. The root acts as a set of registries — definitions live
there exactly once and are referenced from the rest of the model:

| Registry | Type | Purpose |
|---|---|---|
| `dataSources` | `DataSource` (`JdbcDataSource`, `MongoDataSource`) | Reusable data source definitions: bound to a backend service the deployment configured (LDAP `filter`), or materialized by the Data Atlas from their connection coordinates |
| `dataInputs` | `DataInput` | The inputs that provide EObjects to the instance |
| `dataSets` | `DataSet` | The published datasets |
| `services` | `DataService` | The endpoints this instance publishes |
| `exports` | `DistributionExport` | Reusable serialization templates |
| `transformations` | `Transformation` | Data and query transformations |

At runtime, a bootstrap component loads the configuration, registers the
referenced schemas (`EPackage`s) and the configuration objects as OSGi
services, and per-technology configurator components translate them into the
actual runtime pieces — repositories and REST endpoints. `id` values identify
objects across configuration updates, so they must be unique per
configuration.

> The full model reference lives in the
> [configuration model documentation](../org.eclipse.fennec.data.atlas.configuration.model/configuration.md);
> the runtime translation is described in the
> [architecture document](architecture.md).

### Data Inputs

A `DataInput` is anything that provides EObjects; `supportedEClasses` names
the model types it can deliver. Implemented today:

- **`FileDataInput`** — reads EMF resources from a `uri` (a single file or a
  directory). Relative URIs resolve against the configuration file's
  location. The simplest way to serve data — no database required.
- **`JPADataInput`** — reads from a relational database: references a
  `JdbcDataSource` from the registry and optionally a JPA `EntityMappings`
  model (the `eorm` model of the fennec persistence stack) describing how
  model types map to the relational schema. Without an explicit mapping, a
  default mapping is derived from `supportedEClasses`.
- **`MongoDataInput`** — reads from a MongoDB database: references a
  `MongoDataSource` from the registry. No mapping is involved — the fennec Mongo
  backend reads the collections through its BSON codec from the registered
  model types (see [MongoDB Input](#mongodb-input)).

Every input materializes as a read-only repository service inside the
instance; all inputs are **read-only** — the Data Atlas serves data, it does
not modify the underlying sources.

### DataSets and Queries

A `DataSet` is a published dataset: it names its `dataInput`, its `inputType`
(the EClass served), and optionally a **canonical query** that defines its
content. Without a query, a DataSet is simply *all objects of `inputType`*
from its input. With a query, the DataSet is the query's result — including
filters and **declared parameters** that the serving endpoint exposes as HTTP
query parameters (see
[Bound Query Parameters](#bound-query-parameters)).

An endpoint for a DataSet only appears after the backing repository has
successfully validated the query — a DataSet with a broken query never goes
live (and is logged loudly).

### Data Services

A `DataService` exposes DataSets under a `urlContext` (the base path).
Implemented today: **`RestDataService`** — one REST application per service,
with one `configuration` entry per served DataSet. Everything the runtime
needs for that DataSet is on the configuration entry: the `dataSet` reference,
the `path` segment, the optional `batchSize`/`batchSizeLimit` pagination
defaults and the pagination parameter names (`offsetParameterName`, default
`offset`; `limitParameterName`, default `limit`). The service itself carries
only its identity and the `urlContext`.

Also implemented: **`GeoJsonDataService`** (RFC 7946 FeatureCollections, see
[Serving GeoJSON](#serving-geojson)) and **`ODataDataService`** (one OData
v4.01 service root per service, see [Serving OData](#serving-odata)). The
other service kinds in the model (GraphQL, OGC Features, OGC SensorThings,
XMLA, QGis) are placeholders for future milestones.

### Configuration Sources: File vs. Model Atlas

The same configuration model can reach an instance two ways:

- **File mode**: the instance loads a `DataAtlasConfiguration` XMI from the
  file system (`DATA_ATLAS_CONFIG_URI`) and watches it for changes.
- **Model Atlas mode**: the instance retrieves the configuration from a Model
  Atlas registry (scope + registry + object id) and polls it for new
  versions. Schema references in the configuration resolve against the Model
  Atlas schema registry, so the instance needs no local `.ecore` files.

Clients cannot tell the difference — the served endpoints are identical.

---

## The REST Endpoints

### URL Layout

The Jakarta-RS whiteboard serves under the `/rest` context. Each
`RestDataService` becomes one REST application under its `urlContext`, each
configured DataSet is served under its `path`:

```
GET /rest{urlContext}/{path}         # list (paginated)
GET /rest{urlContext}/{path}/{id}    # single object by id
```

For the shipped example (`urlContext="/example"`, one DataSet at
`path="persons"`):

```bash
curl http://localhost:8080/rest/example/persons
curl http://localhost:8080/rest/example/persons/p1
```

The `{id}` is the object's identity as the fennec persistence stack defines it:
the value of the single `iD` attribute, or — for a type identified by several
key attributes, declared with the EAnnotation `http://eclipse.org/fennec/persistence/1.0`,
detail `idFeatures="systemName,deviceID"` — the canonical composite key
`systemName=switch-1,deviceID=port-2` (attribute order as declared). File and
bridge inputs honour both forms, like the JPA and Mongo repositories do.

### Pagination

The list endpoint overlays REST pagination onto the DataSet's query
(`skip`/`top` push-down — the paging happens in the backing repository, not in
memory):

| Parameter | Default | Description |
|---|---|---|
| `offset` | `0` | Number of objects to skip |
| `limit` | `batchSize` of the DataSet configuration, else unlimited | Page size; capped by `batchSizeLimit` if set |

```bash
curl "http://localhost:8080/rest/example/persons?offset=10&limit=5"
```

The parameter *names* are configurable per DataSet configuration
(`offsetParameterName` / `limitParameterName`). A
`batchSizeLimit` on the DataSet configuration caps every request — asking for
more (or for everything) silently returns at most the limit.

### Bound Query Parameters

If a DataSet's canonical query declares parameters, they bind from HTTP query
parameters of the same name and are converted via the declared type hint. A
missing or unconvertible parameter is a `400 Bad Request`.

```bash
# DataSet "persons-by-lastname" declares a 'lastName' parameter
curl "http://localhost:8080/rest/jpa/by-lastname?lastName=Doe"
```

### Content Negotiation

Responses are serialized by the fennec codec via standard HTTP content
negotiation:

| `Accept` | Result |
|---|---|
| `application/json` | JSON |
| `application/xml` | XMI |
| `text/csv` | CSV |
| `application/x-csv-zip` | ZIP with one CSV per serialized EClass |

Which of these a given DataSet actually offers is **configuration**, not a
runtime constant — see the next section. A DataSet that declares no export
serves `application/json` and `application/xml`, which is the behaviour of every
configuration written before exports became executable.

**JSON is the default** whenever a DataSet offers it: a request without
`Accept`, with `Accept: */*`, or with any other header that accepts JSON at
least as well as the alternatives (same or higher quality, same or more
specific media range) is answered with `application/json` — regardless of the
order in which the exports are declared. An explicit preference still wins:
`Accept: text/csv, */*` gets CSV.

### Export Formats: Deciding What a DataSet Serves

The formats an endpoint offers come from the `DistributionExport` templates in
the configuration's `exports` registry, referenced through
`DataAtlasProvider.distributionExport`. The resolution has two cases and no third:

- **the DataSet resolves to no export** (neither its own nor its service's) —
  `application/json` and `application/xml` are served, as before;
- **the DataSet resolves to at least one export** — *exactly* those media types
  are served. Any other `Accept` is answered with `406 Not Acceptable`.

So declaring a CSV export does not *add* CSV, it *defines* the format list. A
DataSet that should offer CSV **and** JSON declares both:

```xml
<exports xsi:type="configuration:CSVDistributionExport" id="csv" name="CSV"
    description="Semicolon separated, no SQL-type row."
    separator=";" includeTypeHeader="false"/>
<exports id="json" name="JSON" description="Plain JSON." mediaType="application/json"/>

<dataSets id="persons" name="Persons" description="..." dataInput="persons-jpa"
    distributionExport="csv json">
  ...
</dataSets>
```

`mediaType` is what makes a format without a dedicated export kind expressible.
A `CSVDistributionExport` does not need it (it defaults to `text/csv`, or
`application/x-csv-zip` when `compressed` is set); JSON and XMI are plain
`DistributionExport`s carrying only `mediaType`.

Exports are **templates**: define the CSV settings once and reference them from
every DataSet that should share them. An export set on a DataSet fully replaces
the enclosing service's — that is the same override-else-default rule as for
`dataInput`.

#### CSV settings

The three CSV attributes map onto fennec codec options rather than being
reimplemented, which fixes their semantics:

| Attribute | Effect |
|---|---|
| `separator` | Field delimiter. Only the first character is used |
| `includeTypeHeader` | Emits an extra **SQL-type row** between header and data. The column header row is always written and cannot be switched off |
| `compressed` | Serves `application/x-csv-zip` — a ZIP with one CSV per serialized EClass, **not** a gzipped single CSV |

```bash
curl -H "Accept: text/csv" http://localhost:8081/rest/pg/persons
# id;firstName;lastName
# p1;Ada;Lovelace
# p2;Grace;Hopper
# p3;Margaret;Hamilton
```

#### Letting clients override the CSV settings

The configuration provides the default; a **whitelisted** client option sent in
the codec's `Codec-Options` request header wins over it **out of the box**.
Since [emf.codec#170](https://github.com/eclipse-fennec/emf.codec/issues/170)
the filter implementing the header attaches to the same applications the
codec's message body handlers select — which covers every Data Atlas
application — and merges onto the shared request option property with client
keys winning; the Data Atlas puts its configured values *underneath*:

```bash
curl -H "Accept: text/csv" -H "Codec-Options: codec.csv.delimiter=|"      http://localhost:8081/rest/pg/persons
```

The whitelist is per codec module and deliberately narrow (for CSV:
`codec.csv.delimiter`, `quoteMode`, `lineEnding`, `charset`,
`dataTypeInSecondRow`, `codec.tabular.referenceMode`); anything else in the
header is ignored. A deployment that wants the configuration to stay the only
source of truth narrows the filter's whiteboard target via Config Admin
(`org.eclipse.fennec.codec.rest.jakartas.filter.ClientCodecOptionsFilter`,
property `osgi.jakartars.application.select`) to the applications — if any —
that may be tuned by clients.

### Error Handling

| Status | Meaning |
|---|---|
| `200 OK` | Success (a list response may be an empty container) |
| `400 Bad Request` | Non-numeric pagination value, missing or unconvertible declared query parameter |
| `404 Not Found` | Unknown DataSet path, or no object with the given id |
| `406 Not Acceptable` | The requested media type is not one of the DataSet's configured export formats |
| `500 Internal Server Error` | Reading from the backing input failed |

### OpenAPI Document

Every `RestDataService` publishes an OpenAPI 3 description of itself at
`{urlContext}/openapi.json` — switch it off with `openAPI="false"` on the
service. The document lists, per DataSet, the list path with its
offset/limit parameters and the parameters its query declares, the by-id
path, the media types the DataSet is served as, and in
`components/schemas` the JSON schemas of the served types (generated from
their EClasses by the Fennec codec). Only the types a response can contain
are described — the served types with their super- and subtypes and the types
of their features — never the rest of their packages, so an internal model
sharing a package with a published type stays private (as for OData
`$metadata`, emf.odata#91). The `servers` entry is the URL the
document was requested at. A published service names the document as the
`endpointDescription` of its DCAT `DataService`.

```bash
curl http://localhost:8080/rest/example/openapi.json
```

The document is served as `application/json`, or as
`application/vnd.oai.openapi+json` on request. Known gap, open in the Fennec
codec: the schemas describe the EMF attributes rather than the codec's
`_id`/`_type` keys of the served JSON
([emf.codec#271](https://github.com/eclipse-fennec/emf.codec/issues/271)).

---

## Writing a Configuration

### Minimal Example: File Input over REST

The complete example — one file input, one DataSet, one REST service
(this is
[`example/dataatlas.xmi`](../org.eclipse.fennec.data.atlas.configuration.model/example/dataatlas.xmi)):

```xml
<?xml version="1.0" encoding="UTF-8"?>
<configuration:DataAtlasConfiguration xmi:version="2.0" xmlns:xmi="http://www.omg.org/XMI"
    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
    xmlns:configuration="https://eclipse.org/fennec/data/atlas/configuration/1.0.0"
    xmlns:atlasconfig="https://eclipse.org/fennec/atlas/configuration/1.0.0"
    name="example" description="One file-based input served over REST.">
  <dataInputs xsi:type="atlasconfig:FileDataInput" id="persons-file" uri="data/persons.xmi">
    <supportedEClasses href="model/person.ecore#//Person"/>
  </dataInputs>
  <dataSets id="persons" name="Persons" dataInput="persons-file">
    <inputType href="model/person.ecore#//Person"/>
    <outputType href="model/person.ecore#//Person"/>
  </dataSets>
  <services xsi:type="configuration:RestDataService" id="persons-rest" name="Persons REST"
      urlContext="/example">
    <configuration id="persons-rest-config" dataSet="persons" path="persons"/>
  </services>
</configuration:DataAtlasConfiguration>
```

Relative URIs (`data/persons.xmi`, `model/person.ecore`) resolve against the
configuration file's own location — a configuration folder is self-contained
and can be mounted anywhere.

Two namespaces are in play: `configuration:` for the Data Atlas types
(`DataSet`, the services, exports, query transformations) and
`atlasconfig:` for the building blocks shared by all Fennec atlases — data
inputs (`FileDataInput`, `MongoDataInput`), data sources (`JdbcDataSource`,
`MongoDataSource`) and the publication declaration `DcatPublication`, from
`org.eclipse.fennec.atlas.configuration.model`. A
`JPADataInput` comes from the shared model's JPA extension and needs a third one,
`xmlns:atlasconfigjpa="https://eclipse.org/fennec/atlas/configuration/jpa/1.0.0"`.

### Relational Data: JPA Input

A `JPADataInput` references a `JdbcDataSource` from the registry. In its
*bound* form (shown here, the original one) the definition carries only an
LDAP filter and the deployment provides the actual `DataSource` service — the
image ships the daanse **PostgreSQL** provider and the driver, so for PostgreSQL
it is configuration only (see the next section). The definition can instead
carry the connection coordinates itself and let the Data Atlas create the
service — see [Data Sources: Bound or Materialized](#data-sources-bound-or-materialized).

```xml
<dataSources xsi:type="atlasconfig:JdbcDataSource" id="persons-db" name="Persons DB" filter="(dataSourceName=personsDs)"/>
<dataInputs xsi:type="atlasconfigjpa:JPADataInput" id="persons-jpa" dataSource="persons-db">
  <supportedEClasses href="model/person.ecore#//Person"/>
</dataInputs>
```

Everything downstream (DataSets, services) is identical to the file case —
DataSets do not know what kind of input feeds them.

**The Data Atlas never creates the schema.** It is a serving layer, so
`eclipselink.ddl-generation` stays at the upstream default `none`. Without an
explicit mapping the names are *derived*, and the derivation is asymmetric:
the table is the EClass name **upper-cased**, the columns are the feature names
**verbatim**, and both are emitted unquoted — so on PostgreSQL an
`id`/`firstName`/`lastName` model reads `person(id, firstname, lastname)`. This
is undocumented upstream
([emf.persistence-jpa#252](https://github.com/eclipse-fennec/emf.persistence-jpa/issues/252)).
If your existing schema does not follow it, pin the names explicitly with
`JPADataInput.persistenceConfig` (an inline `eorm` `EntityMappings`) instead of
adapting the database.

### PostgreSQL End to End

A complete, runnable setup — PostgreSQL, a Model Atlas holding the
configuration, and one atlas-mode Data Atlas serving the table as CSV:

```bash
docker compose -f docker/dockercompose/docker-compose-postgres.yml up -d

curl -H "Accept: text/csv"        http://localhost:8081/rest/pg/persons   # CSV, ';' separated
curl -H "Accept: application/json" http://localhost:8081/rest/pg/persons  # also declared
curl -i -H "Accept: application/xml" http://localhost:8081/rest/pg/persons  # 406 - not declared

# the service is also declared for DCAT publication (see below): the setup
# includes a DCAT.Atlas, and the portal entry mirrors exactly the two exports
curl -H "Accept: application/rdf+xml" http://localhost:8084/rest/datasets/persons
```

The `DataSource` is created from a mounted Configurator file, so no credential
is baked into the image. One factory configuration is all it takes:

```json
"daanse.jdbc.datasource.postgresql.DataSource~persons": {
	"host": "postgres",
	"port:Integer": 5432,
	"dbname": "dataatlas",
	"user": "dataatlas",
	".password": "dataatlas",
	"dataSourceName": "personsDs"
}
```

Three details that are easy to get wrong:

- **`port` needs the typed key** `"port:Integer"`. A bare JSON number arrives as
  a `Long` and the component rejects it with
  `Invalid port number type: java.lang.Long`.
- **`dataSourceName` is not a key of that component.** Every non-dot key of the
  configuration also becomes a **service property**, which is exactly what the
  `JdbcDataSource` filter `(dataSourceName=personsDs)` selects. Keys starting
  with a dot (`.password`) deliberately stay out of the service properties.
- In a standalone Configurator file the directive is
  `:configurator:symbolic-name` — with the hyphen; the whole file is rejected as
  invalid JSON otherwise.

There is no `url` key — the URL is assembled from host/port/dbname. The
component wraps a `PGSimpleDataSource`, i.e. **no connection pool**; pooling is
EclipseLink's (`fennec.jpa.ext.eclipselink.jdbc.connection-pool.*`).

### Data Sources: Bound or Materialized

Every database input references a `DataSource` definition from the
`dataSources` registry — a `JdbcDataSource` for `JPADataInput`, a
`MongoDataSource` for `MongoDataInput`. A definition is realized in exactly one
of two ways:

**Bound** — the definition carries only a `filter`. The deployment configures
the backend service itself (as in the PostgreSQL example above) and the filter
selects it. Nothing else may be set.

```xml
<dataSources xsi:type="atlasconfig:JdbcDataSource" id="persons-db" name="Persons DB"
    filter="(dataSourceName=personsDs)"/>
```

**Materialized** — the definition carries the connection coordinates and the
Data Atlas creates the backend service from them: for JDBC a
`daanse.jdbc.datasource.<driver>.DataSource` factory configuration, for MongoDB
a fennec Mongo client + database. No Configurator file is needed for the
connection any more; it travels with the configuration (file or Model Atlas).

```xml
<dataSources xsi:type="atlasconfig:JdbcDataSource" id="persons-db" name="Persons DB"
    driver="postgresql" host="postgres" port="5432" database="dataatlas" schema="public"
    user="$[env:DATA_ATLAS_DB_USER]" password="$[secret:dataatlas-db-password]">
  <properties key="sslMode" value="prefer"/>
</dataSources>
```

| Attribute | JDBC | MongoDB |
|---|---|---|
| `driver` | `postgresql` (default) or `h2` — the runtime must carry that provider; the image ships PostgreSQL | — |
| `host`, `port` | database host, port (default 5432) | host, port (default 27017) |
| `database` | database name (H2: the identifier) | database name |
| `schema` | default schema (`currentSchema`) | — |
| `authSource`, `flavor` | — | authentication database; server flavor (`mongo`, `ferretdb`, `documentdb-pg`) |
| `user`, `password` | **placeholders only**, see below | **placeholders only**, see below |
| `properties` | driver keys passed through verbatim (`sslMode`, `connectTimeout`, …) | client keys passed through (`liveness.*`, …) |

Declaring both a `filter` and coordinates, or neither, is a configuration
error: the definition is logged as `ERROR` and skipped, and every input over it
stays down until a corrected configuration arrives (the usual lifecycle — no
restart needed).

**Credentials are never part of the configuration.** `user` and `password`
must each be exactly one placeholder — `$[env:NAME]` for an environment
variable of the runtime, or `$[secret:NAME]` for a file `NAME` in the mounted
secrets directory (`/opt/dataatlas/runtime/secrets` in the images, the
Kubernetes/Podman secret-mount pattern). A literal value, or a placeholder with
a `;default=`, is refused. The placeholder is written verbatim into the factory
configuration and substituted by the Felix Config Admin interpolation plugin
only when the backend component receives it — so the secret never exists in
the XMI, in a Model Atlas registry, or in Config Admin's store, and the same
definition resolves against each deployment's own secrets. The Data Atlas
checks at registration that the variable is set / the file exists and reports
a missing one loudly instead of failing later with an opaque connection error.

Other attributes may use placeholders as well (`host="$[env:DB_HOST]"`), but
do not have to.

**Restricting where a materialized definition may connect.** In Model Atlas
mode the configuration arrives over the network, so whoever writes the
registry could point this runtime — with its local credentials — at any host.
The datasource configurator's PID `org.eclipse.fennec.data.atlas.datasource`
takes `host.allowlist` (comma-separated host names); with a list configured,
any other host and any placeholder host is refused. Unset means unrestricted,
which is the sensible default for a mounted configuration file.

```json
"org.eclipse.fennec.data.atlas.datasource": {
	"host.allowlist": "postgres,mongo.internal.example.org"
}
```

### MongoDB Input

A `MongoDataInput` serves collections of a MongoDB database through the fennec
Mongo persistence backend (shipped in the image). It references a
`MongoDataSource`, bound or materialized exactly like the JDBC case:

```xml
<dataSources xsi:type="atlasconfig:MongoDataSource" id="assets-db" name="Assets"
    host="mongo" database="assets" authSource="admin"
    user="$[secret:mongo-user]" password="$[secret:mongo-password]"/>
<dataInputs xsi:type="atlasconfig:MongoDataInput" id="assets-mongo" dataSource="assets-db">
  <supportedEClasses href="model/asset.ecore#//Asset"/>
</dataInputs>
```

Everything downstream is identical to the other inputs. Three things to know:

- **The collection is named after the EClass** — `Person` for
  `person.ecore#//Person`, case-sensitive. There is no collection attribute
  yet; a collection under any other name is not an error but an empty result:
  the endpoint answers `200` with an empty list and nothing is logged.
- **No mapping**, but a document layout: the backend (de)serializes through the
  fennec BSON codec directly from the Ecore metadata. The EMF id is the `_id`
  (a composite id as a structured sub-document), fields carry the feature names,
  references are URIs, and the concrete type is a `_type` URI. For a collection
  holding one EClass a missing `_type` is tolerated on read (the expected type
  carries it) and fields the EClass does not declare are ignored; type
  predicates and polymorphic collections do need `_type`. Collections written by
  the same backend match by construction. The layout and its knobs are
  described in the upstream
  [MongoDB user guide](https://github.com/eclipse-fennec/emf.persistence-jpa/blob/snapshot/docs/mongo-user-guide.md).
- **Liveness gating**: the Mongo client appears only after a successful `ping`
  and disappears when the connection breaks; the database service, the input's
  repository and its DataSets follow. Until MongoDB is reachable the endpoints
  answer 404 — no configuration error is reported, recovery is automatic.

For a bound definition the deployment provides the `MongoDatabase` service
through the upstream PIDs `persistence.mongo.client` (`ident`,
`connectionString`) and `persistence.mongo.database` (`alias`, `database`,
`client.target`), and the definition's filter selects it, e.g.
`filter="(mongo.database.alias=assets)"`.

### Query-Defined DataSets with Parameters

A DataSet can embed a canonical query (fennec query model). This one filters
persons by a `lastName` parameter, which the REST endpoint exposes as an HTTP
query parameter:

```xml
<dataSets id="persons-by-lastname" name="Persons by last name" dataInput="persons-jpa">
  <inputType href="model/person.ecore#//Person"/>
  <outputType href="model/person.ecore#//Person"/>
  <query>
    <from href="model/person.ecore#//Person"/>
    <predicate xsi:type="expression:Comparison" operator="EQ">
      <left xsi:type="expression:PropertyPath">
        <segments xsi:type="ecore:EAttribute" href="model/person.ecore#//Person/lastName"/>
      </left>
      <right xsi:type="expression:ParameterRef" name="lastName"/>
    </predicate>
    <parameters name="lastName">
      <typeHint xsi:type="ecore:EDataType" href="http://www.eclipse.org/emf/2002/Ecore#//EString"/>
    </parameters>
  </query>
</dataSets>
```

(The query needs the additional namespaces
`xmlns:expression="https://eclipse.org/fennec/expression/1.0.0"` and
`xmlns:ecore="http://www.eclipse.org/emf/2002/Ecore"` on the root element;
references to abstract types like `PropertyPath.segments` need an explicit
`xsi:type`.)

### Transforming Data: QVT-O over a Bridge

A DataSet can serve **transformed** objects: a `BridgeRepository` wraps
another input and applies a QVT-O transformation (`QvtoDataTransformation`)
to every loaded object. The REST layer does not change at all — a bridge is just one more
input, so it can be cascaded, and a DataSet on a bridge declares the bridge's
*output* type as its `inputType`.

```xml
<dataInputs xsi:type="configuration:BridgeRepository" id="public-persons-bridge"
    source="persons-file" dataTrafo="person-to-public">
  <supportedEClasses href="model/person-public.ecore#//PublicPerson"/>
</dataInputs>
<dataSets id="public-persons" name="public-persons" description="Public projection."
    dataInput="public-persons-bridge">
  <inputType href="model/person-public.ecore#//PublicPerson"/>
  <outputType href="model/person-public.ecore#//PublicPerson"/>
</dataSets>
<transformations xsi:type="atlasconfigqvto:QvtoDataTransformation" id="person-to-public"
    name="PersonToPublic" description="Projects a Person onto a PublicPerson.">
  <transformation href="trafo/person-to-public.xmi#//@unit"/>
  <supportedEClasses href="model/person.ecore#//Person"/>
  <resultEClasses href="model/person-public.ecore#//PublicPerson"/>
</transformations>
```

The transformation types come from the shared atlas configuration model: the
engine-neutral `DataTransformation` from `atlasconfig`, its QVT-O binding
`QvtoDataTransformation` from the QVT-O extension — declare
`xmlns:atlasconfigqvto="https://eclipse.org/fennec/atlas/configuration/qvto/1.0.0"`
on the root.

A `QvtoDataTransformation` names its executable in exactly one of two ways
(both or neither is refused):

- **`source`: the `.qvto` file**, compiled when the configuration is applied.
  A relative URI resolves against the configuration document. Editing the
  source and saving the configuration is all a change takes:

  ```xml
  <transformations xsi:type="atlasconfigqvto:QvtoDataTransformation" id="person-to-public"
      name="PersonToPublic" source="trafo/person-to-public.qvto">
    <supportedEClasses href="model/person.ecore#//Person"/>
    <resultEClasses href="model/person-public.ecore#//PublicPerson"/>
  </transformations>
  ```

  A source that does not compile keeps every dependent endpoint down, like an
  unresolvable AST.
- **`transformation`: the compiled AST**, the `OperationalTransformation`
  inside a *CompiledUnit* document (fragment `#//@unit`), produced once from
  the `.qvto` source with the fennec m2x engine's `compile()` — a bare parsed
  AST is not storable. This is the form a Model Atlas registry can hold.

The shipped example (`configuration.model/example/trafo/`) carries the source
(`person-to-public.qvto`), both generated documents and the generator
(`AstGen.java`) with regeneration instructions in the `.qvto` header:

```qvto
modeltype PERSON uses 'https://eclipse.org/fennec/data/atlas/example/person/1.0.0';
modeltype PUB uses 'https://eclipse.org/fennec/data/atlas/example/person/public/1.0.0';

transformation PersonToPublic(in src : PERSON, out tgt : PUB);

main() {
    src.rootObjects()[Person]->map toPublic();
}

mapping Person::toPublic() : PublicPerson {
    id := self.id;
    displayName := self.firstName + ' ' + self.lastName;
}
```

Rules the runtime enforces:

- **The bridge runs transformations 1:1**: exactly one `supportedEClasses`
  and one `resultEClasses`, one result object per source object, carrying the
  **same id**. That is what makes pagination push-down and by-id lookups
  through the bridge correct; anything non-1:1 is refused loudly. (The
  transformation types themselves carry no cardinality contract.)
- **Fail-early gating, M4 lifecycle**: a missing or unresolvable
  transformation keeps every dependent endpoint down (404) rather than
  serving untransformed data; fixing the configuration recovers the instance
  without a restart.
- **Queries**: a plain `from`/`skip`/`top` query is pushed down to the
  source repository (the 1:1 contract keeps paging correct). Any richer query
  (predicates, ordering, select, expand, count, ...) is answered by
  transforming every source object and evaluating the query in memory with
  the fennec `MemoryQueries` engine — correct, but every such request reads
  and transforms the whole source. A query the in-memory engine cannot
  evaluate is refused when the DataSet is prepared, so that endpoint stays
  down.
- A configured `queryTrafo` (rewriting output queries into source queries for
  push-down) is not implemented yet; a bridge that declares one stays down.

In **Model Atlas mode** the configuration — including the
`QvtoDataTransformation` — travels through the Model Atlas (seed the
`atlasconfigqvto` schema before an instance that holds one). A `source` must
then be an absolute URI the runtime can read. The CompiledUnit document can
be named two ways:

- by an **absolute URI** the runtime resolves locally (mounted next to the
  data, like every `FileDataInput` in that mode), using the nsURI-referencing
  variant (`person-to-public-atlas.xmi`), or
- by an **EObject registry reference**
  `eobject-registry://<registry>/<key>#<fragment>` (typically
  `eobject-registry://transformations/person-to-public#//@unit`): the
  document lives in a Model Atlas **registry** (its m2x metamodels seeded as
  schemas first), the model.atlas `AtlasEObjectProvider` syncs it into a
  local emf.osgi `EObjectRegistry`, and the bootstrap resolves the reference
  against that registry. A registry or key that is not there **yet** is a
  transient condition — the bootstrap keeps the last good configuration (or
  publishes nothing on first start) and re-applies as soon as the entry
  appears; a reference of the wrong type fails hard like any broken
  configuration.

### Serving GeoJSON

A `GeoJsonDataService` publishes DataSets as RFC 7946 GeoJSON: `GET {path}`
returns a `FeatureCollection`, `GET {path}/{id}` a single `Feature`, media
type `application/geo+json` (plus the pre-RFC `application/vnd.geo+json`
alias) — anything else is a `406`. It is its own service kind because the
mapping of the domain type onto a `Feature` is configuration:

```xml
<services xsi:type="configuration:GeoJsonDataService" id="pois-geo" name="POI GeoJSON"
    description="GeoJSON endpoint publishing the example points of interest." urlContext="/geo">
  <configuration id="pois-geo-config" dataSet="pois" path="pois"
      longitudeFeature="longitude" latitudeFeature="latitude"/>
</services>
```

- The **geometry source** is either the `longitudeFeature`/`latitudeFeature`
  pair of numeric attributes (→ a `Point`; `elevationFeature` optionally
  adds the third coordinate) or `geometryFeature`, a feature already holding
  a `org.geojson.model` `Geometry`, passed through — for example one filled
  by a QVT-O transformation. Declaring both, or neither, keeps the endpoint
  down (a diagnosed configuration error).
- The **Feature id** comes from `idFeature`, defaulting to the type's EMF id
  attribute; the whole object minus the geometry-consumed attributes becomes
  the Feature's `properties`.
- Coordinates are **WGS 84** — RFC 7946 mandates it. Transforming from
  another CRS is a `Transformation` concern, not a serving option.
- Pagination, the canonical query with bound parameters, and the M4
  lifecycle work exactly as on the REST service.

```bash
curl -H "Accept: application/geo+json" http://localhost:8080/rest/geo/pois
# {"type":"FeatureCollection","features":[{"type":"Feature","id":"jentower",
#   "geometry":{"type":"Point","coordinates":[11.5858,50.9296]},
#   "properties":{"id":"jentower","name":"JenTower","category":"landmark"}}, …]}
```

The shipped example is `configuration.model/example/dataatlas-geo.xmi`
(points of interest with WGS 84 coordinates).

### Serving OData

An `ODataDataService` publishes DataSets as **one OData v4.01 service root**
served by the [Fennec OData server](https://github.com/eclipse-fennec/emf.odata):
`GET {urlContext}/` is the service document, `{urlContext}/$metadata` the
CSDL (XML, or JSON via `$format=json`), and every configuration entry one
entity set at `{urlContext}/{entitySetName}`. The root is read-only (writes
answer `405`) and publishes exactly the configured sets — an unlisted set is a
`404`, and neither the Data Atlas configuration model nor other roots' types
appear in its `$metadata`.

```xml
<services xsi:type="configuration:ODataDataService" id="persons-odata" name="Persons OData"
    description="OData service root publishing the example persons." urlContext="/odata/persons">
  <configuration id="persons-odata-config" dataSet="persons" entitySetName="Persons" batchSizeLimit="500"/>
</services>
```

- The **entity type** is the DataSet's `outputType`, the **entity set name**
  comes from `entitySetName` (default: the type's name). OData addresses sets
  by type, so a root serves each type once; because the backend scopes by
  package, all types of one package in a root must come from the same
  `DataInput`.
- The type needs an **entity key**: an `iD` attribute, or — for composite keys
  — the `idFeatures` detail of the `http://eclipse.org/fennec/persistence/1.0`
  annotation on the EClass (the SensiNact history model, for example, has
  neither and cannot be served as OData until it declares one).
- `batchSizeLimit` is the root's **server-side `$top` ceiling** (default 1000):
  a larger page is cut and continued through `@odata.nextLink`. The smallest
  limit declared by the root's configurations applies to all of its sets.
- The **query options** (`$filter`, `$orderby`, `$top`/`$skip`, `$count`,
  `$select`, `$expand`, `$apply`, `$search`) are translated to the canonical
  fennec query and executed through the DataInput's repository: a JPA input
  pushes them into the database, file and bridge inputs evaluate them in
  memory. Whatever a repository cannot do answers an honest `501`.
- A DataSet with a `query` **cannot** be served as OData yet (the base
  predicate would have to be composed with `$filter`); it is a diagnosed
  configuration error and the entity set stays down.
- The root mounts **directly on the HTTP runtime**, not under the REST
  whiteboard's `/rest` prefix — with the docker images the example root is
  `http://localhost:8080/odata/persons`, next to `/rest/...`. The M4
  lifecycle applies: removing the service from the configuration takes the
  root down.

```bash
curl http://localhost:8080/odata/persons/                # service document
curl http://localhost:8080/odata/persons/\$metadata      # CSDL
curl "http://localhost:8080/odata/persons/Persons?\$filter=lastName%20eq%20'Hopper'&\$select=firstName"
# {"@odata.context":"…/$metadata#Persons(firstName)","value":[{"firstName":"Grace"}]}
curl "http://localhost:8080/odata/persons/Persons('p1')"
curl "http://localhost:8080/odata/persons/Persons?\$apply=aggregate(\$count%20as%20Total)"
```

The shipped example is `configuration.model/example/dataatlas-odata.xmi`.
Deployment-wide OData limits and CORS (the `odata.*` keys of the server's
servlet PID, e.g. `odata.cors.origin`) are configuration of the Data Atlas
PID `org.eclipse.fennec.data.atlas.odata`, which passes them to every root it
creates; the same PID names the HTTP runtime the roots mount on
(`http.whiteboard.target`, set to the Data Atlas instance by the runtime
Configurator).

`$metadata` and the service document carry a strong `ETag` and, by default,
`Cache-Control: no-cache`; a client that sends the ETag back in
`If-None-Match` gets `304 Not Modified` while the model is unchanged, and the
new document after a change. `odata.cache.control` on the same PID sets
another directive for every root (e.g. `max-age=300`, empty = none; the ETag
stays). Behind a gateway, list `ETag` in `Access-Control-Expose-Headers` so
browser clients can read it. Excel / Power Query keeps its own persistent
cache regardless: if it still reports an outdated model, close Excel and
delete `%LOCALAPPDATA%\Microsoft\Office\16.0\PowerQuery\Cache`. A Data Atlas without the `odata` bundle serves no OData and is
otherwise unchanged; a declared `ODataDataService` is then ignored.

An `ODataDataService` can be declared for
[DCAT publication](#publishing-to-a-dcat-portal) like any other service kind:
the root becomes a `dcat:DataService` whose `endpointDescription` is its
`$metadata` document and whose `dct:conformsTo` names the OData
specifications it serves, with one `application/json` distribution per entity
set.

### Serving OGC API Features

An `OgcFeaturesDataService` publishes DataSets as **one OGC API - Features
root** served by the
[Fennec OGC API Features server](https://github.com/eclipse-fennec/emf.ogc.features):
`GET {urlContext}` is the landing page, `{urlContext}/conformance` the
conformance declaration (Part 1 Core, GeoJSON and HTML, Part 3 Filtering with
CQL2 text and JSON), `{urlContext}/api` the OpenAPI document,
`{urlContext}/collections` the collections and
`{urlContext}/collections/{collectionId}/items` the features of one — a
GeoJSON `FeatureCollection` with `bbox`, `datetime`, `limit` and CQL2 `filter`
parameters, `.../items/{featureId}` one `Feature`. The root is read-only and
publishes exactly the configured collections — an unlisted collection is a
`404`, even when its EClass is annotated. `{urlContext}/collections?f=qgs`
is a ready-made QGIS project of the root, and `{urlContext}/viewer/` a
MapLibre map viewer of its layers.

```xml
<services xsi:type="configuration:OgcFeaturesDataService" id="assets-ogc" name="Leisure pool assets"
    description="OGC API - Features root publishing the assets of the leisure pool." urlContext="/ogc/assets"
    defaultLimit="50">
  <configuration id="pools-collection" dataSet="pools"/>
  <configuration id="benches-collection" dataSet="benches" collectionId="benches" geometryFeature="geometry"
      idFeature="id" layerGroup="Furniture" style="#8d6e63">
    <bboxFeatures>minX</bboxFeatures>
    <bboxFeatures>minY</bboxFeatures>
    <bboxFeatures>maxX</bboxFeatures>
    <bboxFeatures>maxY</bboxFeatures>
  </configuration>
</services>
```

- The **feature type** is the DataSet's `outputType`. Its **geometry** is a
  containment reference to the `Geometry` class of the GeoJSON EMF model
  (`https://geojson.org/model/2016#//Geometry`, bundle `org.geojson.model`) —
  a real model, not a data type, so a schema loaded at runtime resolves it
  through the package registry like any other cross-model reference. A JPA
  input stores the GeoJSON child as one CLOB column of its parent
  (emf.persistence-jpa#363, nothing to configure), XMI carries it as a
  child element. The column is atomic: a query path into the geometry is not
  possible, which is what the bounding box is for. Four
  optional numeric attributes hold the persisted **bounding box** (`minX`,
  `minY`, `maxX`, `maxY`), so `bbox` requests push down as range predicates
  instead of testing every geometry; a date attribute serves the `datetime`
  parameter.
- **Override-else-default.** An EClass carrying the
  `https://eclipse.org/fennec/ogc/features` annotation of emf.ogc.features
  (`collection=true` with `id`, `title`, `geometry`, `bbox`, `temporal`,
  `idAttribute`, `layerGroup`, `style`; the attribute details are inherited
  from supertypes) is served as annotated — a configuration entry with just the
  DataSet is enough. Every feature set on the
  `OgcFeaturesDataServiceConfiguration` (`collectionId`, `title`, `idFeature`,
  `geometryFeature`, `bboxFeatures`, `temporalFeature`, `layerGroup`, `style`)
  replaces the annotation's value, and a schema **without** the annotation —
  one resolved from a Model Atlas, say — is served through these features
  alone (title then defaults to the DataSet's name). The collection id defaults
  to the annotation's `id`, else the type name, and must be unique per root.
- A collection needs a **feature id** (`idFeature`, else the type's `iD`
  attribute) and a **geometry** (`geometryFeature`, else the annotation's
  `geometry`, else the type's single GeoJSON reference — an annotated type
  whose annotation names none is then declared by the Data Atlas with the
  found reference); a DataSet whose type
  has none is a diagnosed configuration error and the collection stays down. The same holds for a DataSet with a `query` (its base predicate
  cannot be composed with the collection filters yet), a declaration naming an
  attribute the type lacks, and two DataSets of one package served from
  different `DataInput`s in one root (the feature source scopes by package).
- `defaultLimit` is the page size without a `limit` parameter (server default
  10), `maxLimit` the ceiling a larger `limit` is cut to (10000); pages carry
  `next` links.
- **Filters push down** through the DataInput's repository: a JPA input
  evaluates `bbox` (over the bbox attributes), `datetime` and the CQL2
  predicate in the database, file and bridge inputs in memory. Spatial
  predicates of CQL2 (`S_INTERSECTS` etc.) are tested exactly on the
  geometries of the candidate page.
- The root mounts **directly on the HTTP runtime**, not under the REST
  whiteboard's `/rest` prefix — with the docker images the example root is
  `http://localhost:8080/ogc/assets`. The M4 lifecycle applies: removing the
  service from the configuration takes the root down.
- Whoever writes the features keeps the bbox attributes consistent with the
  geometry: `bbox` filters on them in the store, the exact relation is then
  checked on the geometry. In the example XMI the GeoJSON model writes the
  point's coordinates as Java-serialized hex text (its derived `data`
  attribute) — generate such files, do not edit them by hand.

```bash
curl http://localhost:8080/ogc/assets                            # landing page
curl http://localhost:8080/ogc/assets/collections                # the configured collections
curl "http://localhost:8080/ogc/assets/collections/pools/items?limit=2"
curl "http://localhost:8080/ogc/assets/collections/pools/items?bbox=11.619,50.906,11.62,50.907"
curl "http://localhost:8080/ogc/assets/collections/pools/items?filter=waterTemperature%20%3E%2025"
curl "http://localhost:8080/ogc/assets/collections/benches/items/bench-2"
curl -o assets.qgs "http://localhost:8080/ogc/assets/collections?f=qgs"   # open in QGIS
# the map viewer: http://localhost:8080/ogc/assets/viewer/
```

The shipped example is `configuration.model/example/dataatlas-ogc.xmi` over
`example/model/asset.ecore` and `example/data/assets.xmi`. Deployment-wide
server settings are configuration of the Data Atlas PID
`org.eclipse.fennec.data.atlas.ogc`: `http.whiteboard.target` names the HTTP
runtime the roots mount on (set to the Data Atlas instance by the runtime
Configurator), `public.base.url` (`DATA_ATLAS_PUBLIC_BASE_URL`) the public base
the roots' links are built on behind a proxy, and any `ogc.*` key is passed
to every root's servlet configuration with the prefix stripped (e.g.
`ogc.corsOrigin`, `ogc.layerFolders`). A Data Atlas without the `ogc` bundle
serves no OGC API Features and is otherwise unchanged; a declared
`OgcFeaturesDataService` is then ignored.

### Referencing Schemas

How the `href`s to EClasses are written depends on the config-source mode:

- **File mode**: reference local `.ecore` files relative to the
  configuration (`model/person.ecore#//Person`). Ship the `.ecore` files next
  to the configuration.
- **Model Atlas mode**: reference schemas by their **nsURI**
  (`https://example.org/person/1.0.0#//Person`). The references resolve
  against the Model Atlas schema registry of the instance's scope — upload
  the schemas there first, **dependencies before dependants**: a schema
  uploaded before one it references keeps a dangling proxy (model.atlas#322). The
  configuration model builds on the shared atlas configuration model
  (`atlasconfig`, nsURI `https://eclipse.org/fennec/atlas/configuration/1.0.0`)
  and, for query-defined DataSets, references the fennec `query` model (which
  references the `expression` model); a `JPADataInput` needs the shared model's
  JPA extension (`atlasconfigjpa`), which references `atlasconfig` and the fennec
  `eorm` model; a `QvtoDataTransformation` needs its QVT-O extension
  (`atlasconfigqvto`). The compose seeder (`docker/dockercompose/seed`) uploads
  `expression`, `query`, `eorm`, `atlasconfig`, `atlasconfigjpa` and
  `atlasconfigqvto` before `configuration.ecore`; `seed/models` holds copies of
  the three shared schemas (the JPA one with its references rewritten to nsURIs,
  fennec.models#11).
  Compare the two example variants:
  [`dataatlas.xmi`](../org.eclipse.fennec.data.atlas.configuration.model/example/dataatlas.xmi)
  (file) vs.
  [`dataatlas-atlas.xmi`](../org.eclipse.fennec.data.atlas.configuration.model/example/dataatlas-atlas.xmi)
  (Model Atlas).

---

## Configuration Lifecycle

Configuration changes reach a **running** instance without a restart. Every
update is applied as a diff keyed by the objects' `id`s: unchanged objects
keep their registrations, so untouched DataSets keep serving through an
update; only what actually changed is torn down and re-created.

### File Mode: Watching the Configuration File

The instance watches its configuration file. Editing (or replacing) the file
triggers a debounced reload — save the file, and within a second or two the
new state is live:

```bash
# add a DataSet + service configuration to the mounted file, then:
curl http://localhost:8080/rest/example/persons2   # the new endpoint appears
curl http://localhost:8080/rest/example/persons    # untouched ones keep serving
```

Deleting the configuration file tears the published configuration down
(loudly); restoring it brings the instance back.

### Model Atlas Mode: Staged Updates

The instance polls its configuration object every
`DATA_ATLAS_REFRESH_INTERVAL` milliseconds (default 300000 = 5 minutes).
Because the configuration lives in a final (read-only) stage, updates flow
through the Model Atlas **stage workflow**: upload the new version into the
writable `draft` stage, then transition it to `release`:

```bash
# 1. upload the new version into the draft stage
curl -X POST -H "Content-Type: application/xmi" --data-binary @dataatlas-v2.xmi \
  "http://modelatlas:8080/atlas/rest/dataatlas/registries/configurations/stages/draft/dataatlas?name=dataatlas&override=true"

# 2. transition it to the final release stage
curl -X POST -H "Content-Type: application/json" \
  -d '{"objectId": "dataatlas", "targetStage": "release"}' \
  "http://modelatlas:8080/atlas/rest/dataatlas/registries/configurations/stages/draft/actions/transition"
```

The instance picks the new version up on its next refresh. Note that **each
Model Atlas stage resolves against its own schema view** — the schemas the
configuration references must be present in both the `draft` and the
`release` stage, or the draft upload fails to deserialize.

### Failure Semantics

A broken new configuration — unresolvable schema references, a wrong root
element, a deleted file — **fails hard**: the published configuration is torn
down (endpoints answer 404) and the error is logged loudly. The watcher/poll
keeps running, so publishing a corrected version recovers the instance
automatically. A transient Model Atlas fetch error (network hiccup) does
*not* tear anything down — the instance keeps serving its current state and
retries on the next refresh.

---

## Publishing to a DCAT Portal

A Data Atlas can register its data as open data with a
[DCAT.Atlas](https://github.com/eclipse-fennec/dcat.atlas) portal and keep the
portal in sync with the running configuration. Publication is **an option a
deployment adds**: nothing is published unless the configuration declares it,
and a runtime without the publication bundles installed is a complete Data
Atlas. If a configuration *does* declare publications while no handler bundle
is installed, the bootstrap logs a warning — the data services serve
regardless.

### Declaring a Publication

Publication is declared in the configuration model: a `DcatPublication` (a
type of the shared atlas configuration model; the `publications` element needs
no `xsi:type`) in the root's `publications` registry, referenced from the `DataService` (a
`DataSet` can reference its own to override catalog or metadata). **Nothing is
published that does not declare it** — a service without a `publication`
reference never reaches the portal, whatever its kind. All three servable
kinds can be declared: `RestDataService`, `ODataDataService` and
`OgcFeaturesDataService`.

```xml
<services xsi:type="configuration:RestDataService" id="persons-rest" name="Persons REST"
    description="REST endpoint publishing the example persons." urlContext="/example"
    publication="open-data">
  <configuration id="persons-rest-config" dataSet="persons" path="persons"/>
</services>
<publications id="open-data" catalog="example"
    publisherName="Eclipse Fennec Data Atlas example"
    licenseUri="http://dcat-ap.de/def/licenses/dl-by-de/2.0"
    rightsHolderName="Eclipse Fennec"
    contactName="Eclipse Fennec Data Atlas example" contactEmail="fennec-dev@eclipse.org"
    contactUrl="https://github.com/eclipse-fennec/data.atlas">
  <keywords>persons</keywords>
</publications>
```

The target `catalog` is expected to exist in the portal — creating catalogs
is deliberately not the Data Atlas's job. Metadata is **derived by default
and overridden explicitly**: title falls back to the provider's name,
description to the provider's description (else to the documentation
annotation of its model type). `publisherName` and `licenseUri` cannot be
derived and are required by the portal — leaving them out is a diagnosed
configuration error, logged with what is missing.

Two more statements are optional and appear only when set, on the DataService
and every Dataset alike:

- **Rights holder** — `rightsHolderName` (and optionally `rightsHolderUri`)
  becomes `dct:rightsHolder`, for entries whose rights lie with somebody other
  than the publisher (a utility publishing data whose rights the city holds).
- **Contact point** — `contactName`, `contactEmail` and `contactUrl` become a
  `vcard:Organization` in `dcat:contactPoint` (`fn`, `hasEmail`, `hasURL`); a
  plain e-mail address is published as a `mailto:` IRI.

The licence (`licenseUri`) is stated on the distributions only, which is what
the portal's shapes ask for.

### Connecting the Portal

*Which* portal to talk to is deployment configuration, not part of the
model. Two pieces:

1. **The dcat.atlas client** — a Config Admin factory configuration (PID
   `org.eclipse.fennec.dcat.atlas.client`), injected like any other extra
   configuration via a mounted Configurator JSON:

   ```json
   {
     ":configurator:resource-version": 1,
     ":configurator:symbolic-name": "org.eclipse.fennec.data.atlas.dcat.client.config",
     ":configurator:version": "1.0.0",
     "org.eclipse.fennec.dcat.atlas.client~portal": {
       "dcat.portal": "portal",
       "base.uri": "http://dcatatlas:8080/rest/"
     }
   }
   ```

   With more than one portal configured, `DcatPublication.portal` selects by
   the `dcat.portal` name. The client has more knobs than this minimal,
   unauthenticated example — authentication (`auth.type`: bearer token,
   API key or mTLS, with credentials taken from the environment), timeouts
   and readiness checks. Until the dcat.atlas user guide grows a client
   chapter ([dcat.atlas#40](https://github.com/eclipse-fennec/dcat.atlas/issues/40)),
   the authoritative key reference is the client's metatype,
   [`DcatAtlasClientConfig`](https://github.com/eclipse-fennec/dcat.atlas/blob/snapshot/org.eclipse.fennec.dcat.atlas.client.osgi/src/org/eclipse/fennec/dcat/atlas/client/osgi/DcatAtlasClientConfig.java).

2. **The public base URL** — `DATA_ATLAS_PUBLIC_BASE_URL`, the address the
   portal's consumers reach this Data Atlas under (behind a reverse proxy
   that is not the address the container sees). It is the **host**, without
   a mount prefix: every advertised URL is built from it the way the kind is
   mounted — a `RestDataService` below the REST whiteboard's context path
   (`https://data.example.org/rest/history/numeric`), an OData or OGC API
   Features root directly under it (`https://data.example.org/ogc/assets`).
   The context path is the `rest.context.path` of the publication PID
   (default `rest`, matching the runtime's `jersey.context.path`). Declared
   publications without a base URL are a configuration error. *Before
   2026-09-30 the variable had to include `/rest`, which broke the OData and
   OGC URLs; a REST-only deployment that still sets it that way now
   advertises `/rest/rest/...` and has to drop the suffix.*

The [compose setup](../docker/dockercompose/docker-compose-dcat.yml) wires
all of this end to end: a portal, a one-shot catalog seeder, and a file-mode
Data Atlas publishing the example.

### What Reaches the Portal

Only **metadata and references** — payload never leaves the Data Atlas. The
mapping is DataService-first, matching the model's own structure:

| Data Atlas | Portal | Key content |
|---|---|---|
| `DataService` | `dcat:DataService` | endpoint URL = public base + `urlContext`, an `endpointDescription` and a `dct:conformsTo` where the kind has one |
| `DataSet` | `dcat:Dataset` | title/description/keywords/themes, linked `servesDataset` and into the catalog |
| resolved `DistributionExport` | `dcat:Distribution` | access URL = the endpoint that serves it, media type, license |

What a `dcat:Distribution` *is* depends on the service kind, because the
endpoint is a different thing in each:

| Service kind | Endpoint | `endpointDescription` | `dct:conformsTo` | One distribution per |
|---|---|---|---|---|
| `RestDataService` | public base + `/rest` + `urlContext` | `…/openapi.json`, if `openAPI` is on | *(none — no specification to name)* | resolved `DistributionExport` (JSON and XMI when none are declared) |
| `ODataDataService` | public base + `urlContext` | `…/$metadata` (the CSDL document) | OData [v4.0](https://docs.oasis-open.org/odata/odata/v4.0/odata-v4.0-part1-protocol.html) and [v4.01](https://docs.oasis-open.org/odata/odata/v4.01/odata-v4.01-part1-protocol.html) Part 1: Protocol | entity set, `application/json`, conforming to the root's `$metadata` |
| `OgcFeaturesDataService` | public base + `urlContext` | `…/api` (the OpenAPI document) | [OGC API - Features - Part 1: Core](http://www.opengis.net/doc/IS/ogcapi-features-1/1.0) | collection, `application/geo+json`, at `…/collections/<id>/items` |

Only REST services sit below `/rest`; OData and OGC roots mount directly on
the HTTP runtime, and the catalog entry says so (see
[`DATA_ATLAS_PUBLIC_BASE_URL`](#common)).

#### Which specification an endpoint conforms to

Which specification an endpoint implements is a property of the **server**
behind it, not of the configuration model — so it is not declared per service,
and the Data Atlas does not keep its own copy. Both servers state it
themselves, and each is asked in the way its answer is shaped:

| Kind | Where the statement comes from | Why |
|------|-------------------------------|-----|
| `ODataDataService` | `ODataVersions.SPECIFICATIONS`, a constant of emf.odata | every root of one server implements the same versions, so a constant is the whole truth |
| `OgcFeaturesDataService` | the `ConformanceDeclaration` service of **that root** | conformance is not fixed: it grows with the filter languages installed beside the root |

For OData this means both versions are stated, because a root really does
serve either — it negotiates per request on `OData-MaxVersion` and advertises
`Org.OData.Core.V1.ODataVersions = "4.0 4.01"` in its own `$metadata`.

For OGC API Features it means the catalog entry says what that root actually
answers at `/conformance`: OGC API - Features Part 1 alone for a plain root,
and Part 1, Part 3 and CQL2 for a root with a filter language beside it. A
root whose servlet is not up yet — publication can precede it — is published
as conforming to the core standard, and the entry is corrected to the root's
own answer on the next sync.

> A filter language installed **after** a root is published does not by itself
> re-sync the catalog: the declaration service is not re-registered, only its
> answer changes. The next configuration change picks it up. Install what a
> root is meant to serve before, or alongside, the configuration that
> publishes it.

A deployment that means to state something else can, without waiting for a
new Data Atlas or touching the servers:

| Variable | Default | Description |
|----------|---------|-------------|
| `DATA_ATLAS_ODATA_CONFORMS_TO` | *(what the emf.odata server states)* | Whitespace-separated IRIs an OData root is published as conforming to |
| `DATA_ATLAS_OGC_FEATURES_CONFORMS_TO` | *(what each OGC root declares)* | Whitespace-separated IRIs an OGC API Features root is published as conforming to |

They map to `odata.conforms.to` / `ogc.features.conforms.to` on the
publication PID, so a Config Admin consumer can pass a real `String[]`
instead. **Unset or empty keeps the servers' own statements** — an empty
environment variable does not erase them. Setting either value takes the
server out of the loop for that kind, including the per-root distinction for
OGC: one list is then published for every root of that kind.

Each value must be an IRI: that is what the portal's own model validation
(`AboutIsIri`) enforces, and a value that fails it is diagnosed as a
configuration error — naming the key and the offending value — rather than
sent and refused.

> Both servers publish what they implement, so the Data Atlas reads it instead
> of defaulting it:
> [emf.odata#162](https://github.com/eclipse-fennec/emf.odata/issues/162) and
> [emf.ogc.features#39](https://github.com/eclipse-fennec/emf.ogc.features/issues/39).
> A configuration cannot make an OData root misreport itself either
> ([emf.odata#164](https://github.com/eclipse-fennec/emf.odata/issues/164)).

The REST distributions mirror exactly what the endpoint serves: the resolved
exports, or the runtime defaults (JSON and XMI) when none are declared. The
registration is idempotent and re-runs in full on every configuration change;
a provider that disappears from the configuration is **withdrawn** from the
portal. Identifiers are the configuration ids (overridable via
`DcatPublication.identifier`), so they survive restarts, reloads and a
redeployment against another portal.

### Robustness and Observability

The portal is never on the critical path: an unreachable, slow or rejecting
portal does not stop the Data Atlas from serving. Transient failures are
retried on an interval (`DATA_ATLAS_DCAT_RETRY_INTERVAL`); a portal-side
validation refusal is treated as a configuration error and not retried until
the configuration changes.

Every published provider is observable without reading the portal: the
handler registers one `PublicationStatus` service per provider
(`data.atlas.config.id` = provider id) whose `data.atlas.publication.state`
property is `PENDING`, `REGISTERED`, `RETRYING` or `ERROR`, with the last
error message and timestamp on the service — and every state change is
logged.

---

## Configuration Reference

Both images are configured through environment variables.

### Common

| Variable | Default | Description |
|----------|---------|-------------|
| `DATA_ATLAS_HTTP_PORT` | `8080` | HTTP port of the REST endpoints |
| `DATA_ATLAS_PUBLIC_BASE_URL` | *(unset)* | Public base URL this instance is reachable under — the host, without `/rest`: REST services are advertised below `/rest`, OData and OGC roots directly under it. The endpoint/distribution base of [DCAT publications](#publishing-to-a-dcat-portal) and of the OGC roots' links. Only needed when publications are declared or an OGC root sits behind a proxy |
| `DATA_ATLAS_DCAT_RETRY_INTERVAL` | `30000` | Retry interval (ms) for transiently failed DCAT portal registrations |
| `DATA_ATLAS_ODATA_CONFORMS_TO` | *(this release's OData specifications)* | Whitespace-separated IRIs an OData root is published as conforming to; see [Which specification an endpoint conforms to](#which-specification-an-endpoint-conforms-to). Empty keeps the default |
| `DATA_ATLAS_OGC_FEATURES_CONFORMS_TO` | *(this release's OGC API Features specification)* | The same for OGC API Features roots |

### File variant

| Variable | Default | Description |
|----------|---------|-------------|
| `DATA_ATLAS_CONFIG_URI` | `/opt/dataatlas/runtime/data/dataatlas.xmi` | Path of the `DataAtlasConfiguration` XMI. The image ships no file there - an absent one means *unconfigured*, not broken |

### Model Atlas variant

| Variable | Default | Description |
|----------|---------|-------------|
| `MODEL_ATLAS_BASE_URI` | `http://modelatlas:8080/atlas/rest` | Base URI of the Model Atlas REST API |
| `DATA_ATLAS_SCOPE` | `dataatlas` | Model Atlas scope holding the configuration |
| `DATA_ATLAS_REGISTRY` | `configurations` | Registry within the scope |
| `DATA_ATLAS_OBJECT_ID` | `dataatlas` | Object id of the `DataAtlasConfiguration` instance |
| `DATA_ATLAS_REFRESH_INTERVAL` | `300000` | Poll interval for configuration updates, in milliseconds (also bounds the client cache revalidation) |

### Docker Image Details

Both images are distroless Java 21 images (no shell, no package manager)
running as the non-root user `65532` — anything you mount must be readable by
that uid. Fixed layout:

| Path | Purpose |
|---|---|
| `/opt/dataatlas` | Application home (runtime jar) |
| `/opt/dataatlas/runtime/data` | Data directory, **empty in the image** - mount the configuration (plus the schemas and data it references) here |
| `/opt/dataatlas/runtime/etc/logback.xml` | Logging configuration — mount your own file over it to change logging |
| `/opt/dataatlas/runtime/log` | Log files |
| `/opt/dataatlas/runtime/secrets` | Secrets directory (see below) |
| `/tmp/dataatlas` | Temp directory |

**Secrets**: all configuration values support the Felix Config Admin
interpolation plugin. Besides the `$[env:…]` environment interpolation used
throughout this guide, `$[secret:<name>]` resolves to the content of the file
`/opt/dataatlas/runtime/secrets/<name>` — mount credential files there (e.g.
a docker/k8s secret with a database password) instead of passing them as
environment variables.

**Additional OSGi configuration**: the runtime uses the standard OSGi
Configurator, so extra configurations (e.g. a `DataSource` factory
configuration for a JPA deployment) can be injected without rebuilding the
image via `JAVA_TOOL_OPTIONS=-Dconfigurator.initial=file:///path/to/config.json`
pointing at a mounted Configurator JSON — the same pattern the
[compose setup](../docker/dockercompose/README.md) uses to configure the
Model Atlas. Note that a JPA deployment additionally needs the JDBC
driver/pool *bundles*, which do require a custom runtime assembly.

---

## Further Reading

- [Architecture](architecture.md) — how the configuration model becomes
  running services, and the configuration lifecycle in detail
- [The configuration model](../org.eclipse.fennec.data.atlas.configuration.model/configuration.md) —
  full model reference (all types, the override-else-default trias, runtime
  constraints)
- [Combined compose setups](../docker/dockercompose/README.md) — the
  file-vs-atlas example stack and how the Model Atlas side is assembled
- [JPA input details](../org.eclipse.fennec.data.atlas.input.jpa/readme.md) —
  how a `JPADataInput` maps to the fennec persistence stack
- [Model Atlas User Guide](https://github.com/eclipse-fennec/model.atlas/blob/snapshot/docs/user-guide.md) —
  scopes, registries, stages, and the schema APIs referenced throughout this
  guide
