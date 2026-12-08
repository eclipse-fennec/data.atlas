# Data Atlas — Architecture

## Positioning

The **Data Atlas** is the counterpart to the
[Model Atlas](https://github.com/eclipse-fennec/model.atlas):

| | Model Atlas | Data Atlas |
|---|---|---|
| Subject | Schemas & models (`EPackage`, `EClass`) | **Instances / data** (`EObject`) |
| Core question | "Which models exist, how are they versioned/validated?" | "Where does data live, how is it loaded, transformed, and served?" |

## Guiding idea

A Data Atlas instance is described entirely by an **EMF configuration model**
(`DataAtlasConfiguration`, see
[`configuration.ecore`](../org.eclipse.fennec.data.atlas.configuration.model/model/configuration.ecore)).
The model is the single source of truth, not scattered Config Admin JSONs.

The Data Atlas is a separate, horizontally scalable component: multiple
instances can run side by side (e.g. to spread load), each described by its own
`DataAtlasConfiguration`. An instance obtains its configuration in one of two
modes — **from the file system** or **by retrieving it from the Model Atlas**.

**Design decision (2026-08-20): exactly one `DataAtlasConfiguration` per
instance.** An instance is one runtime (one framework, one process/container);
scaling out or separating concerns means running more instances, not feeding
several configurations into one. The `DataAtlasBootstrap` component is
therefore deliberately a singleton, not a factory component.

A **Bootstrap** component loads the model and registers the contained
configuration objects (e.g. each `RestDataService`, each `DataInput`) as OSGi
services. Per-technology **configurator components** pick these config services
up whiteboard-style and create the actual runtime pieces — data importers,
REST/GraphQL endpoints, DCAT providers — and tear them down again when the
config service disappears.

Every config service carries `data.atlas.config.id` (the object's `id`),
`data.atlas.config.type` (its EClass name) and `data.atlas.name` (the
instance name). The objects are handed out as detached copies without a
resource, so in file mode the location of the configuration document travels
as `data.atlas.config.base.uri`: a configurator of any input type — including
one from a bundle outside this repository — resolves its relative file
references (a mapping file, a transformation source) against it with
`ConfigurationUris.resolve(value, serviceProperties)` from the `api` bundle.
The bootstrap itself only absolutizes `FileDataInput.uri`. In Model Atlas mode
there is no document location and the property is absent.

A config service is registered under the model interfaces of its EClass, **with
the context of the bundle that defines that type** — not with the bootstrap's
(data.atlas#34). The framework hands a reference only to a bundle for which
every `objectClass` name is assignable, and `isAssignableTo` is `false` when
the registering bundle has no source for a name's package. Registered by the
bootstrap, a configuration type from a bundle it is not wired to (a third-party
`DataInput` subtype in its own EPackage) would be invisible to every
configurator. The defining bundle sees its own type and all supertypes, so a
new configuration type needs nothing but its model bundle and a configurator
that binds it with DS. Dynamic EClasses fall back to the bootstrap's context.

```mermaid
flowchart TB
    subgraph CONFIG["Configuration model (EMF/XMI) — the single source of truth"]
        ROOT["DataAtlasConfiguration (root)"]
        DS["DataSources<br/>(JdbcDataSource, MongoDataSource)"]
        IN["DataInputs<br/>(JPA, Mongo, File, Bridge)"]
        SET["DataSets"]
        SVC["DataServices<br/>(REST/OData/OGC/QGis/XMLA/GraphQL)"]
        EXP["DistributionExports<br/>(CSV, ... templates)"]
        TRAFO["Transformations (QVT)"]
        ROOT --> DS & IN & SET & SVC & EXP & TRAFO
    end

    SRC["Config source:<br/>file system | Model Atlas"] -->|provides| CONFIG
    CONFIG -->|loads| BOOT["Bootstrap<br/>(registers configuration objects as OSGi services)"]

    BOOT -->|config services picked up by<br/>per-technology configurators| RT
    subgraph RT["Runtime"]
        IMP["Data importer + QVT"]
        REPO["Repositories / DataInputs"]
        REST["Endpoint generation<br/>(Jakarta-RS whiteboard, ...)"]
        DCAT["DCAT provider<br/>(distributions from DataServices)"]
    end

    subgraph MA["Model Atlas"]
        EPKG["EPackage / schema registry"]
    end

    RT -->|resolves EClasses via| MA
    DCAT --> CAT[("DCAT catalog / open-data portal")]
    REST --> CLIENTS(("Clients"))
```

## Current state vs. target

Implemented today:

- **Model bundle**: `configuration.model` — `DataAtlasConfiguration` root with
  containment registries (data sources, inputs, data sets, services, exports,
  transformations); the JPA mapping type is referenced from the `eorm` model of
  `org.eclipse.fennec.persistence.orm`, a `DataSet` can carry a canonical
  query (`org.eclipse.fennec.query.model`, embedded in the configuration XMI).
  Example instance in `configuration.model/example/`.
- **Inputs are repositories**: every `DataInput` materializes as an upstream
  `ReadRepository` service (`org.eclipse.fennec.persistence.repository.api`),
  correlated via `persistence.repository.id` = input id — there is no
  Data-Atlas-private source SPI. `input.file` registers a read-only,
  file-backed implementation per `FileDataInput`; `input.jpa` translates a
  `JPADataInput` into the fennec persistence factory configurations (EORM
  mapping derived from `supportedEClasses`, entity-mapping persistence unit
  bound to the `JdbcDataSource` — by its filter, or by the marker of the
  service the datasource configurator materialized — read-only
  `fennec.repository.jpa`), whose repository service *is* the input's runtime
  representation; `input.mongo` does the same for a `MongoDataInput` with one
  read-only `fennec.repository.mongo` over the `MongoDataSource`.
- **Data sources are modeled** (`datasource`): a `DataSource` definition is
  either *bound* (filter → a backend service the deployment configured, the
  original mode) or *materialized* (connection coordinates → the backend's
  Config Admin factory configurations: daanse `DataSource` for JDBC, fennec
  Mongo client + database for MongoDB), validated as exactly-one-of at
  registration. Credentials are never values: `user`/`password` are
  `$[env:NAME]`/`$[secret:NAME]` placeholders the Felix interpolation plugin
  resolves in the consuming runtime; a literal is refused. A per-runtime host
  allow-list bounds what a network-delivered configuration may connect to.
- **Serving slice**: `bootstrap` (loads the configuration XMI, registers
  referenced EPackages and the configuration objects as OSGi services), `api`
  (property constants), `rest` (one Jakarta-RS whiteboard application per
  `RestDataService`, reading through per-request repository leases; DataSet
  queries are prepare-validated before an endpoint appears, REST pagination
  pushes down as `skip`/`top`, declared query parameters bind from HTTP query
  parameters; fennec codec serialization), `runtime.config` (resource-only
  Configurator: Felix HTTP + whiteboard + bootstrap config, env-var driven).
- **Export formats are configuration**: the `DistributionExport`
  templates a DataSet resolves to define the media types its endpoint offers —
  none resolved keeps the JSON/XMI defaults, at least one makes exactly those
  the served set and anything else a `406`. `ExportFormats` in the `rest` bundle
  performs that resolution and translates a `CSVDistributionExport` into the
  fennec codec's CSV options, which the codec's message body writer picks up
  from its per-request option property. `@Produces` lists what the runtime can
  write; the per-DataSet restriction is negotiated in the resource, which also
  makes JSON the default whenever it is offered (the JAX-RS variant selection
  would otherwise break ties by declaration order).
- **Model Atlas config mode**: `bootstrap` carries a second component
  (`DataAtlasModelAtlasBootstrap`) that fetches the configuration instance from
  a Model Atlas registry through the model.atlas client stack (per-scope
  `ReadableScopeService`) and feeds the same registrar pipeline; the
  `runtime.config.atlas` Configurator wires the client (env-var driven), and
  the `_docker_atlas` bndrun / `docker/dataatlas-atlas` image package it.
- **DCAT publication** (data.atlas#4): the omittable
  `publication.dcat` bundle tracks `DataService` configuration services whose
  configuration references a `DcatPublication` (the shared
  `atlasconfig:DcatPublication`, fennec.models#37) and keeps them registered with a
  DCAT.Atlas portal through the dcat.atlas client — DataService-first
  (`dcat:DataService` with the public endpoint URL), its DataSets as
  `dcat:Dataset`, one `dcat:Distribution` per resolved export, and the
  membership links re-asserted on every sync (the portal's PUT replaces).
  All three servable kinds are publishable, each described as what it is: a
  REST service by its OpenAPI document, an OData root by its `$metadata` and
  the OData specifications it serves, an OGC API Features root by its OpenAPI
  document and the OGC API Features core standard — the specifications as
  `dct:conformsTo` (data.atlas#47). Which specification an endpoint
  implements is a property of the server behind it, not of the configuration
  model, and this bundle keeps no copy of either answer: emf.odata states its
  own as constants (`ODataVersions.SPECIFICATIONS` of the constants-only
  `…odata.protocol.api` bundle, emf.odata#162 — every root of one server
  implements the same versions), emf.ogc.features as a `ConformanceDeclaration`
  service **per root** (emf.ogc.features#39 — conformance is not fixed, it
  grows with the filter languages installed beside the root, so only the
  running root knows it; `…ogc.features.api.conformance` is a package with no
  `uses:` constraints, so reading it pulls in neither EMF nor the feature SPI).
  A root that has not declared yet is published as conforming to the core
  standard and corrected on the next sync. The deployment can state something
  else instead (`odata.conforms.to` / `ogc.features.conforms.to` on the
  publication PID, env-backed; unset is what lets the servers answer), with the
  value validated against the portal's own `AboutIsIri` constraint before
  anything is sent.
  Providers that disappear from the configuration are withdrawn. The portal is
  never on the critical path: all portal I/O runs off the config events on one
  worker, transient failures retry, portal-side refusals become a non-retried
  configuration-error state. One `PublicationStatus` service per published
  provider makes the outcome observable; a configuration that declares
  publications with no handler installed is diagnosed by the bootstrap (a
  marker-keyed check — the core has no DCAT dependency, DA-DCAT-1/3). The
  portal endpoint is deployment configuration (the client's Config-Admin
  factory PID); the public base URL comes from
  `DATA_ATLAS_PUBLIC_BASE_URL` — the host; the mapper adds the REST
  whiteboard's context path (`rest.context.path`, default `rest`) for
  `RestDataService`s and nothing for OData and OGC roots, which mount
  directly on the HTTP runtime (data.atlas#19).
- **GeoJSON serving**: a `GeoJsonDataService` publishes DataSets
  as RFC 7946 GeoJSON (`application/geo+json`) — `GET {path}` a
  `FeatureCollection`, `{path}/{id}` a `Feature` — through its own
  configurator/resource pair in the `rest` bundle, sharing the repository
  lease, query and pagination plumbing. The Feature mapping is configuration
  (longitude/latitude attributes → `Point`, or a passthrough
  `org.geojson.model` geometry feature; remaining attributes become
  `properties`), validated at endpoint registration. Serialization goes
  through the fennec GeoJSON codec, whose content-type registration was
  emf.codec#168; `@RequireCodecGeoJson` (emf.codec#201) makes the codec a
  resolve-time requirement of the `rest` bundle, like its CSV/JSON siblings.
- **OData serving**: the omittable `odata` bundle
  tracks `ODataDataService` configuration services and the `ReadRepository`s
  of their inputs like the REST/GeoJSON configurators do, but serves nothing
  itself — it configures the Fennec OData server (emf.odata) through Config
  Admin. One service becomes one OData v4.01 *service root*: a factory
  configuration of the `ODataServlet` mounted at `{urlContext}/*` on the Data
  Atlas HTTP runtime with the package/entity-set allowlist derived from the
  configurations (emf.odata#77/#78), a request-limits filter instance, and per
  `DataInput` one repository-backed `QueryService` (emf.odata#79) over the
  input's `ReadRepository`, tied to the root by a marker property its
  `QueryService.target` selects. Query options are thereby pushed through the
  same facade every service kind reads through. For that the file and bridge
  repositories became real query repositories: prototype-scoped (the facade's
  contract — one instance per lease), evaluating canonical queries with the
  persistence stack's reference in-memory engine (`MemoryQueries`) and
  declaring its capabilities honestly, which also gives REST/GeoJSON
  query-defined DataSets over file inputs. Fail-early gating: no key, a
  query-defined DataSet, colliding set names/types or two inputs for one
  package keep the entity set down with a loud log; roots follow the M4
  lifecycle (torn down on removal, rebuilt on change). Deployment-wide
  `odata.*` keys of the Data Atlas PID are passed through to every root, with
  one exception: the three properties the server states about *itself*
  (`odata.versions`, `odata.conforms.to`, `odata.conformance.level`,
  emf.odata#162) are not, because a Configuration Admin property outranks a
  component property ([OSGi Cmpn] 112.6) and passing one through would make
  the root misreport what it implements to everything reading the registry. DCAT publication maps
  an OData root DataService-first: the root as `endpointURL`, its `$metadata`
  as `endpointDescription` and as the entity set distribution's
  `dct:conformsTo`, the OData specifications the server serves (4.0 and 4.01,
  negotiated per request) as the service's own `dct:conformsTo`
  (data.atlas#47), one JSON distribution per entity set.
- **OGC API Features serving** (data.atlas#16): the omittable
  `ogc` bundle follows the OData pattern — it tracks `OgcFeaturesDataService`
  configuration services and the `ReadRepository`s of their inputs and
  configures the Fennec OGC API Features server (emf.ogc.features) through
  Config Admin. One service becomes one API root: a factory configuration of
  the `OgcFeaturesServlet` mounted at `{urlContext}` and `{urlContext}/*` on
  the Data Atlas HTTP runtime (emf.ogc.features#10) whose `collections`
  allowlist holds exactly the configured collections (#11); per `DataInput`
  one repository feature source over the input's `ReadRepository`, tied to
  the root by a marker property its `source.target` selects, so `bbox`,
  `datetime` and CQL2 push down through the same facade as everything else;
  per DataSet whose type is not annotated — or whose configuration overrides
  the annotation — one configured collection (#12, override-else-default:
  annotation values, the configuration's on top, DataSet name/description as
  last resort); and the map viewer below the root. The geometry of a feature
  type is a containment reference to the `Geometry` class of the GeoJSON EMF
  model (`https://geojson.org/model/2016`) — modelling it as an EDataType
  with instance class `org.geojson.Geometry` was a mistake: a dynamic package
  resolves such an instance class through the ecore bundle's class loader and
  then holds no value at all, which a fragment on `org.eclipse.emf.ecore`
  only papered over (emf.ogc.features#15, reverted by #16). The server takes
  the reference as the collection geometry (emf.ogc.features#14), JPA stores
  the GeoJSON child as one CLOB column of its parent (emf.persistence-jpa#363);
  the configurator hands the reference over — an annotated type whose
  annotation names no geometry is declared with the detected reference.
  Gating: no feature id, no geometry, a query-defined
  DataSet, an unknown attribute, colliding collection ids or two inputs for
  one package keep the collection down; roots follow the M4 lifecycle. DCAT
  publication maps a root DataService-first: the landing page as
  `endpointURL`, `/api` as `endpointDescription`, one `application/geo+json`
  distribution per collection (`/collections/{id}/items`); the QGIS project is
  not a dataset distribution and is left to the root's own links.
- **Data transformations**: the transformation types come from the shared
  atlas configuration model (`atlasconfig:DataTransformation`, QVT-O binding
  `atlasconfigqvto:QvtoDataTransformation`, fennec.models#12). The
  `transformation` bundle turns every `QvtoDataTransformation` configuration
  service into a ready-to-execute `DataTransformer` (fennec m2x QVT-O engine;
  either the compiled AST — the `OperationalTransformation` inside a
  CompiledUnit document the configuration references, copied with its whole
  document at registration — or a `.qvto` source compiled on apply), and the
  `input.bridge` bundle registers one read-only `ReadRepository` per
  `BridgeRepository` that reads from the source input's repository and
  transforms — the REST layer is untouched, bridges cascade, and the 1:1
  contract (one result per source object, same id) keeps `skip`/`top`
  push-down and by-id lookups correct. Fail-early gating throughout: a
  missing, unresolvable or non-1:1 transformation keeps every dependent
  endpoint down, and the M4 lifecycle recovers it. In Model Atlas mode the
  configuration carries the transformation; the unit document is named either
  by an absolute local URI or by
  `eobject-registry://<registry>/<key>#<fragment>` — the document then lives
  in a Model Atlas registry, synced into a local emf.osgi `EObjectRegistry`
  by the model.atlas `AtlasEObjectProvider`, and the atlas bootstrap resolves
  the reference against that registry (a missing registry or key is
  transient: keep the last good state, re-apply on the registry's change
  events). The transformation configurator binds the DS `QvtoEngine` — since
  emf.m2x#245 every engine component uses the shared emf.osgi ResourceSet's
  package registry, so registrar-registered EPackages and the engine agree on
  type identity.
- **Runtime assembly**: bndruns (`_base`/`_local`/`_docker`/`_docker_atlas`)
  including the JPA/EclipseLink stack, distroless docker images (`file-*` and
  `atlas-*` tags). The images deliberately contain **no** models, configuration
  or data: an instance started without a mount is *unconfigured* — it publishes
  nothing and watches its configuration location, so mounting one later brings
  it up without a restart. Everything an example needs is mounted in, or
  deposited in the Model Atlas. The runtime carries
  the fennec CSV codec and — the daanse PostgreSQL
  `DataSource` provider plus the JDBC driver, so a PostgreSQL deployment needs
  configuration only; other databases still need their own provider bundle. The
  schema always belongs to the database (`eclipselink.ddl-generation` stays
  `none`). OSGi integration tests (`tests`, H2-backed for the JPA slice,
  docker-gated for the compose setups and for the PostgreSQL + CSV example).

Not yet implemented: the other DataService kinds, importers, query
transformations (a bridge with a configured `queryTrafo` stays down), a
platform-wide data source catalog (a Model Atlas registry of definitions
shared between components) and the `Deployment`/`Tenant` layer that would
pick a definition per tenant.

## Configuration lifecycle

Configuration changes reach a **running** instance without a restart; the
mechanics differ per config source, the application path is shared:

- **Shared diff semantics** (`ConfigurationRegistrar`): every apply is an
  id-keyed diff against the currently published state. EPackages are keyed by
  nsURI and kept while the instance is identical; configuration objects are
  keyed by their id and kept while they are structurally equal
  (`EcoreUtil.equals`) *and* reference no replaced package — everything else
  is re-registered, removed objects are unregistered. Consumers therefore see
  service dynamics only for what actually changed; untouched DataSets keep
  serving through a reload.
- **File mode** (`DataAtlasBootstrap`): a Daanse `io.fs.watcher` whiteboard
  listener watches the configuration file (debounced, 1s) and triggers a
  reload into a fresh ResourceSet; a changed `config.uri` arrives via Config
  Admin (`@Modified`). Note the watchservice matches the listener pattern
  against the **full path string**, not the file name.
- **Model Atlas mode** (`DataAtlasModelAtlasBootstrap`): a scheduled refresh
  polls the registry every `refresh.interval.ms` (default 300000, env
  `DATA_ATLAS_REFRESH_INTERVAL`). The client cache must revalidate at the same
  cadence (`cache.ttl.ms` — unset/≤0 means *cache forever*), which the atlas
  runtime config couples to the same env variable. Updates enter through the
  Model Atlas stage workflow: upload into `draft`, transition to `release`
  (final stages reject direct updates); schemas must be seeded into **both**
  stages, since each stage resolves against its own package view.
- **Failure semantics — fail hard**: a broken new configuration (unresolvable
  proxies, wrong root, deleted file, empty registry entry) tears the published
  configuration down and logs loudly; the watcher/poll keeps running, so a
  corrected version recovers the instance. A transient Model Atlas fetch error
  (network) only warns and keeps the current state.

## Key dependencies

| Stack | Provider |
|---|---|
| EMF on OSGi (EPackage registry, codegen) | [eclipse-fennec/emf.osgi](https://github.com/eclipse-fennec/emf.osgi) |
| Persistence stack (repository facade, JPA/EclipseLink, `eorm`/query/expression models) | [eclipse-fennec/emf.persistence-jpa](https://github.com/eclipse-fennec/emf.persistence-jpa) via the `fennecPersistence` bnd library |
