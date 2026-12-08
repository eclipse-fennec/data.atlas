/**
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *   Data In Motion Consulting - initial implementation
 */
package org.eclipse.fennec.data.atlas.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Dictionary;
import java.util.Enumeration;
import java.util.Hashtable;
import java.util.List;

import org.eclipse.fennec.data.atlas.api.DataAtlasConstants;
import org.eclipse.fennec.data.atlas.api.PublicationStatus;
import org.eclipse.fennec.dcat.atlas.client.api.DcatAtlasClient;
import org.eclipse.fennec.odata.protocol.api.ODataVersions;
import org.eclipse.fennec.ogc.features.api.conformance.ConformanceClasses;
import org.eclipse.fennec.ogc.features.api.conformance.ConformanceDeclaration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.extension.ExtendWith;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.test.common.annotation.InjectBundleContext;
import org.osgi.test.common.annotation.InjectService;
import org.osgi.test.junit5.context.BundleContextExtension;
import org.osgi.test.junit5.service.ServiceExtension;

import dcat.Dataset;
import dcat.Distribution;

/**
 * Milestone 8 (data.atlas#4), portal-independent half: a configuration whose
 * DataService declares a {@code DcatPublication} is registered with the portal
 * client — DataService-first, its DataSets and their Distributions along, the
 * membership links asserted — and removing the declaration withdraws it. The
 * portal is a recording double here; what a real portal accepts and refuses is
 * the docker-gated {@code DcatPortalIntegrationTest}.
 *
 * <p>
 * All three publishable service kinds are covered: the REST service with its
 * exports as distributions, the OGC API Features root with one GeoJSON
 * distribution per collection, and the OData root with one JSON distribution
 * per entity set, its {@code $metadata} document and its protocol
 * specification as {@code dct:conformsTo} (data.atlas#47).
 */
@ExtendWith(BundleContextExtension.class)
@ExtendWith(ServiceExtension.class)
@TestMethodOrder(OrderAnnotation.class)
public class DcatPublicationIntegrationTest {

	private static final String PUBLIC_BASE = "https://data.example.org";
	/**
	 * The specifications an OData root is published as conforming to by
	 * default (data.atlas#47) — both versions, because the emf.odata server
	 * negotiates per request and advertises {@code "4.0 4.01"} in its CSDL.
	 * Taken from the server's own constant (emf.odata#162), not repeated: the
	 * test asserts that the catalogue states what the server states, which is
	 * the point — a literal here would keep passing while the two drift apart.
	 */
	private static final List<String> ODATA_SPECIFICATIONS = ODataVersions.SPECIFICATIONS;
	/**
	 * The standard every OGC API Features root satisfies. What a root is
	 * actually published as conforming to is NOT this alone: it is what the
	 * root declares, which grows with the filter languages installed beside it
	 * (emf.ogc.features#39) — so the tests below compare the catalogue with
	 * the root's own declaration and use this only to prove the comparison is
	 * not vacuous.
	 */
	private static final String OGC_FEATURES_SPECIFICATION = ConformanceClasses.FEATURES_PART_1_STANDARD;
	private static final String PUBLICATION_PID = "org.eclipse.fennec.data.atlas.publication.dcat";
	/**
	 * The GenModel documentation of {@code Person} in the example
	 * {@code person.ecore} — what derivation v1 turns into the dataset
	 * description when the DataSet declares none. The atlas-mode twin
	 * ({@link DcatPublicationAtlasModeIntegrationTest}) expects the very same
	 * text after the Model Atlas round-trip.
	 */
	static final String PERSON_DOCUMENTATION = "A person of the example data set - id, first name and last name.";

	private static RecordingDcatAtlasClient portal;
	private static ServiceRegistration<DcatAtlasClient> portalRegistration;
	private static Configuration publicationConfig;
	private static Configuration bootstrapConfig;
	private static Path configFile;
	private static String v1;

	@BeforeAll
	static void setup(@InjectBundleContext BundleContext bundleContext,
			@InjectService ConfigurationAdmin configAdmin) throws Exception {
		Path dataDir = extractTestData(bundleContext);
		configFile = dataDir.resolve("dataatlas-dcat.xmi");
		v1 = Files.readString(configFile, StandardCharsets.UTF_8);

		portal = new RecordingDcatAtlasClient();
		Dictionary<String, Object> portalProps = new Hashtable<>();
		portalProps.put("dcat.portal", "mock");
		portalRegistration = bundleContext.registerService(DcatAtlasClient.class, portal, portalProps);

		publicationConfig = configAdmin.getConfiguration(PUBLICATION_PID, "?");
		Dictionary<String, Object> publicationProps = new Hashtable<>();
		publicationProps.put("public.base.url", PUBLIC_BASE);
		publicationProps.put("retry.interval.ms", 2_000L);
		publicationConfig.update(publicationProps);

		bootstrapConfig = BootstrapConfigs.fresh(configAdmin);
		Dictionary<String, Object> bootProps = new Hashtable<>();
		bootProps.put("config.uri", configFile.toUri().toString());
		bootstrapConfig.update(bootProps);
	}

	@AfterAll
	static void tearDown() throws Exception {
		if (bootstrapConfig != null) {
			bootstrapConfig.delete();
		}
		if (publicationConfig != null) {
			publicationConfig.delete();
		}
		if (portalRegistration != null) {
			portalRegistration.unregister();
		}
	}

	@Test
	@Order(1)
	void declaredServiceIsPublishedServiceFirst(@InjectBundleContext BundleContext bundleContext) throws Exception {
		awaitState(bundleContext, "dcat-persons-rest", PublicationStatus.STATE_REGISTERED, 60_000);

		// the service, DataService-first: the endpoint under the public base,
		// below the REST whiteboard's context path where the service is mounted
		dcat.DataService service = portal.dataServices.get("dcat-persons-rest");
		assertNotNull(service, "expected the DataService to be registered");
		assertEquals(PUBLIC_BASE + "/rest/dcat-example", service.getEndpointURL().get(0));
		assertEquals(PUBLIC_BASE + "/rest/dcat-example/openapi.json", service.getEndpointDescription().get(0));
		assertEquals("Persons REST", service.getTitle().get(0).getValue());
		assertNotNull(service.getPublisher(), "expected a publisher");
		assertEquals("Data Atlas integration suite", service.getPublisher().getName().get(0).getValue());
		assertRightsHolderAndContact(service);

		// its dataset, with derived metadata and the declared keywords; the
		// fixture's DataSet has no description, so it comes from the GenModel
		// documentation annotation of the output type
		Dataset dataset = portal.datasets.get("dcat-persons");
		assertNotNull(dataset, "expected the DataSet to be registered");
		assertEquals("persons", dataset.getTitle().get(0).getValue());
		assertEquals(PERSON_DOCUMENTATION, dataset.getDescription().get(0).getValue());
		assertEquals(2, dataset.getKeyword().size());
		assertRightsHolderAndContact(dataset);

		// no exports declared: the runtime defaults JSON and XMI become the
		// distributions, each pointing at the endpoint that serves them
		Distribution json = portal.distributions.get("dcat-persons/json");
		Distribution xml = portal.distributions.get("dcat-persons/xml");
		assertNotNull(json, "expected a distribution for the JSON default");
		assertNotNull(xml, "expected a distribution for the XMI default");
		assertEquals(PUBLIC_BASE + "/rest/dcat-example/persons", json.getAccessURL().get(0));
		assertEquals("http://www.iana.org/assignments/media-types/application/json", json.getMediaType());
		assertNotNull(json.getLicense(), "expected the declared license on the distribution");
		assertEquals("http://dcat-ap.de/def/licenses/dl-by-de/2.0", json.getLicense().getAbout());

		// the membership links a PUT replace would have dropped
		assertTrue(portal.links.contains("catalog:test-catalog<-service:dcat-persons-rest"), portal.links.toString());
		assertTrue(portal.links.contains("catalog:test-catalog<-dataset:dcat-persons"), portal.links.toString());
		assertTrue(portal.links.contains("service:dcat-persons-rest<-dataset:dcat-persons"), portal.links.toString());
		assertTrue(portal.links.contains("distribution:dcat-persons/json<-service:dcat-persons-rest"),
				portal.links.toString());
	}

	@Test
	@Order(2)
	void ogcRootIsPublishedWithOneGeoJsonDistributionPerCollection(@InjectBundleContext BundleContext bundleContext)
			throws Exception {
		awaitState(bundleContext, "dcat-assets-ogc", PublicationStatus.STATE_REGISTERED, 60_000);

		// the root DataService-first: the landing page as endpoint, the OpenAPI
		// document as its description - directly under the public base, since
		// OGC roots mount on the HTTP runtime and not under /rest (data.atlas#19:
		// one public base, a REST service and an OGC root advertised where each
		// is mounted)
		dcat.DataService service = portal.dataServices.get("dcat-assets-ogc");
		assertNotNull(service, "expected the OGC DataService to be registered");
		assertEquals(PUBLIC_BASE + "/dcat-ogc", service.getEndpointURL().get(0));
		assertEquals(PUBLIC_BASE + "/rest/dcat-example",
				portal.dataServices.get("dcat-persons-rest").getEndpointURL().get(0));
		assertEquals(PUBLIC_BASE + "/dcat-ogc/api", service.getEndpointDescription().get(0));
		// what the root implements (data.atlas#47) — not a constant of this
		// release but the root's own declaration, which names Part 3 and CQL2
		// as well once a filter language is installed beside it
		List<String> declared = declaredStandards(bundleContext, "dcat-assets-ogc");
		assertTrue(declared.contains(OGC_FEATURES_SPECIFICATION),
				() -> "the root must at least declare the core standard: " + declared);
		// awaited, not asserted outright: a root is published as soon as it is
		// declared, which can be before its servlet — and therefore its
		// ConformanceDeclaration — exists. The entry then states the core
		// standard and is corrected to the root's own answer when the
		// declaration binds, which is one more sync
		awaitConformsTo("dcat-assets-ogc", declared, 60_000);

		// one GeoJSON distribution per collection: the annotated id for the
		// pools, the configured id for the benches
		Distribution pools = portal.distributions.get("dcat-pools/ogc-features");
		Distribution benches = portal.distributions.get("dcat-benches/ogc-features");
		assertNotNull(pools, "expected the pools collection as a distribution: " + portal.distributions.keySet());
		assertNotNull(benches, "expected the benches collection as a distribution: " + portal.distributions.keySet());
		assertEquals(PUBLIC_BASE + "/dcat-ogc/collections/pools/items", pools.getAccessURL().get(0));
		assertEquals(PUBLIC_BASE + "/dcat-ogc/collections/benches/items", benches.getAccessURL().get(0));
		assertEquals("http://www.iana.org/assignments/media-types/application/geo+json", pools.getMediaType());
		assertTrue(portal.links.contains("service:dcat-assets-ogc<-dataset:dcat-pools"), portal.links.toString());
		assertTrue(portal.links.contains("distribution:dcat-benches/ogc-features<-service:dcat-assets-ogc"),
				portal.links.toString());
	}

	/**
	 * data.atlas#47: an OData root reaches the catalog as the textbook
	 * {@code dcat:DataService} — the service root as endpoint, its CSDL
	 * document as {@code endpointDescription} and as the entity set
	 * distribution's {@code dct:conformsTo}, the OData specification as the
	 * service's own {@code dct:conformsTo}.
	 */
	@Test
	@Order(3)
	void odataRootIsPublishedWithMetadataAndConformsTo(@InjectBundleContext BundleContext bundleContext)
			throws Exception {
		awaitState(bundleContext, "dcat-persons-odata", PublicationStatus.STATE_REGISTERED, 60_000);

		// the root itself: like the OGC root it mounts on the HTTP runtime, not
		// under the REST whiteboard's context path (data.atlas#19)
		dcat.DataService service = portal.dataServices.get("dcat-persons-odata");
		assertNotNull(service, "expected the OData DataService to be registered: " + portal.dataServices.keySet());
		assertEquals(PUBLIC_BASE + "/dcat-odata", service.getEndpointURL().get(0));
		assertEquals(PUBLIC_BASE + "/dcat-odata/$metadata", service.getEndpointDescription().get(0));
		assertEquals(ODATA_SPECIFICATIONS, standards(service.getConformsTo()));
		assertEquals("Persons OData", service.getTitle().get(0).getValue());
		assertRightsHolderAndContact(service);

		// the entity set's dataset: its own, so the REST service's dcat:Dataset
		// over the same input stays what it is (data.atlas#24)
		Dataset dataset = portal.datasets.get("dcat-odata-persons");
		assertNotNull(dataset, "expected the OData DataSet to be registered: " + portal.datasets.keySet());
		assertEquals("Persons", dataset.getTitle().get(0).getValue());
		assertEquals("persons", portal.datasets.get("dcat-persons").getTitle().get(0).getValue(),
				"the REST service's dataset must not have been overwritten");

		// one entity set = one JSON distribution, at the set under the root, and
		// the root's CSDL document is the schema it conforms to
		Distribution entitySet = portal.distributions.get("dcat-odata-persons/odata");
		assertNotNull(entitySet, "expected the entity set as a distribution: " + portal.distributions.keySet());
		assertEquals(PUBLIC_BASE + "/dcat-odata/Persons", entitySet.getAccessURL().get(0));
		assertEquals("http://www.iana.org/assignments/media-types/application/json", entitySet.getMediaType());
		assertEquals(List.of(PUBLIC_BASE + "/dcat-odata/$metadata"), standards(entitySet.getConformsTo()));
		assertNotNull(entitySet.getLicense(), "expected the declared license on the distribution");

		// and the membership links, as for every other shape
		assertTrue(portal.links.contains("catalog:test-catalog<-service:dcat-persons-odata"), portal.links.toString());
		assertTrue(portal.links.contains("service:dcat-persons-odata<-dataset:dcat-odata-persons"),
				portal.links.toString());
		assertTrue(portal.links.contains("distribution:dcat-odata-persons/odata<-service:dcat-persons-odata"),
				portal.links.toString());
	}

	/**
	 * data.atlas#47: which specification an endpoint implements is a property
	 * of the server behind it, not of the configuration model — so the
	 * deployment can correct the statement without a new release of the Data
	 * Atlas, and one configured value carries several IRIs, which is the only
	 * way a single environment variable can name two.
	 */
	@Test
	@Order(4)
	void theDeploymentCanCorrectTheSpecification(@InjectBundleContext BundleContext bundleContext)
			throws Exception {
		configureOdataSpecifications("https://example.org/spec/odata-9 https://example.org/spec/odata-9-json");
		awaitConformsTo("dcat-persons-odata",
				List.of("https://example.org/spec/odata-9", "https://example.org/spec/odata-9-json"), 60_000);

		// the key names the OData kind only — the OGC root keeps its own
		awaitConformsTo("dcat-assets-ogc", declaredStandards(bundleContext, "dcat-assets-ogc"), 60_000);

		// cleared again: this release's defaults, not "no statement at all" —
		// the runtime Configurator writes an empty value when the environment
		// variable is unset, and that must not erase the entry
		configureOdataSpecifications("");
		awaitConformsTo("dcat-persons-odata", ODATA_SPECIFICATIONS, 60_000);
	}

	/**
	 * A configured specification that is not an IRI would be refused by the
	 * portal's own model validation ({@code AboutIsIri}), parking the provider
	 * in the non-retried ERROR state with a portal-side message. It is
	 * diagnosed here instead, before anything is sent, and the diagnosis names
	 * the key to fix.
	 */
	@Test
	@Order(5)
	void aSpecificationThatIsNotAnIriIsDiagnosed(@InjectBundleContext BundleContext bundleContext)
			throws Exception {
		configureOdataSpecifications("4.01");
		awaitState(bundleContext, "dcat-persons-odata", PublicationStatus.STATE_ERROR, 60_000);
		String message = statusMessage(bundleContext, "dcat-persons-odata");
		assertTrue(message.contains("odata.conforms.to"), "the diagnosis must name the key to fix: " + message);
		assertTrue(message.contains("4.01"), "the diagnosis must name the offending value: " + message);

		// scoped to the kind the key names: the REST service publishes on
		awaitState(bundleContext, "dcat-persons-rest", PublicationStatus.STATE_REGISTERED, 60_000);

		configureOdataSpecifications("");
		awaitState(bundleContext, "dcat-persons-odata", PublicationStatus.STATE_REGISTERED, 60_000);
	}

	@Test
	@Order(6)
	void removedDeclarationWithdrawsFromThePortal(@InjectBundleContext BundleContext bundleContext) throws Exception {
		Files.writeString(configFile, v1.replace(" publication=\"dcat-open-data\"", ""), StandardCharsets.UTF_8);

		long deadline = System.currentTimeMillis() + 60_000;
		while (System.currentTimeMillis() < deadline
				&& (portal.dataServices.containsKey("dcat-persons-rest") || portal.datasets.containsKey("dcat-persons"))) {
			Thread.sleep(500);
		}
		assertTrue(portal.deletions.contains("datasets:dcat-persons"), portal.deletions.toString());
		assertTrue(portal.deletions.contains("data-services:dcat-persons-rest"), portal.deletions.toString());
		// every shape is withdrawn, the OData root included
		assertTrue(portal.deletions.contains("data-services:dcat-persons-odata"), portal.deletions.toString());
		assertTrue(portal.deletions.contains("datasets:dcat-odata-persons"), portal.deletions.toString());

		// the status service of the withdrawn provider is gone
		deadline = System.currentTimeMillis() + 30_000;
		while (System.currentTimeMillis() < deadline && statusReference(bundleContext, "dcat-persons-rest") != null) {
			Thread.sleep(500);
		}
		assertEquals(null, statusReference(bundleContext, "dcat-persons-rest"),
				"expected the PublicationStatus of the withdrawn provider to be unregistered");
	}

	/**
	 * Rewrites the publication PID with another {@code odata.conforms.to},
	 * keeping the rest of what {@link #setup} configured. A String where the
	 * attribute is a {@code String[]} is what the runtime Configurator writes
	 * too, so this exercises the same coercion.
	 */
	private static void configureOdataSpecifications(String specifications) throws Exception {
		Dictionary<String, Object> props = new Hashtable<>();
		props.put("public.base.url", PUBLIC_BASE);
		props.put("retry.interval.ms", 2_000L);
		props.put("odata.conforms.to", specifications);
		publicationConfig.update(props);
	}

	/** Polls the portal double until the provider states exactly these standards. */
	private static void awaitConformsTo(String providerId, List<String> expected, long timeoutMs)
			throws Exception {
		long deadline = System.currentTimeMillis() + timeoutMs;
		List<String> last = List.of();
		while (System.currentTimeMillis() < deadline) {
			dcat.DataService service = portal.dataServices.get(providerId);
			last = service == null ? List.of() : standards(service.getConformsTo());
			if (expected.equals(last)) {
				return;
			}
			Thread.sleep(200);
		}
		assertEquals(expected, last, "'" + providerId + "' never stated the expected dct:conformsTo");
	}

	/** The message of a provider's {@code PublicationStatus}, or empty when it has none. */
	private static String statusMessage(BundleContext bundleContext, String providerId) throws Exception {
		ServiceReference<PublicationStatus> reference = statusReference(bundleContext, providerId);
		if (reference == null) {
			return "";
		}
		PublicationStatus status = bundleContext.getService(reference);
		try {
			return status == null ? "" : String.valueOf(status.message());
		} finally {
			bundleContext.ungetService(reference);
		}
	}

	/** The IRIs of a {@code dct:conformsTo} list. */
	/**
	 * What the OGC API Features root of the given configuration id declares it
	 * conforms to, read from its {@code ConformanceDeclaration} service — the
	 * same source the publication reads, so the assertions compare the
	 * catalogue against the server rather than against a copy of its answer.
	 */
	private static List<String> declaredStandards(BundleContext bundleContext, String configId) throws Exception {
		Collection<ServiceReference<ConformanceDeclaration>> references = bundleContext
				.getServiceReferences(ConformanceDeclaration.class, "(data.atlas.config.id=" + configId + ")");
		assertFalse(references.isEmpty(), () -> "no ConformanceDeclaration for '" + configId + "'");
		ServiceReference<ConformanceDeclaration> reference = references.iterator().next();
		ConformanceDeclaration declaration = bundleContext.getService(reference);
		try {
			return declaration.standards();
		} finally {
			bundleContext.ungetService(reference);
		}
	}

	private static List<String> standards(List<terms.Standard> conformsTo) {
		return conformsTo.stream().map(terms.Standard::getAbout).toList();
	}

	/** Polls the provider's {@code PublicationStatus} until it reports the wanted state. */
	static void awaitState(BundleContext bundleContext, String providerId, String state, long timeoutMs)
			throws Exception {
		long deadline = System.currentTimeMillis() + timeoutMs;
		String last = "<no status service>";
		while (System.currentTimeMillis() < deadline) {
			ServiceReference<PublicationStatus> reference = statusReference(bundleContext, providerId);
			if (reference != null) {
				PublicationStatus status = bundleContext.getService(reference);
				try {
					if (status != null) {
						if (state.equals(status.state())) {
							return;
						}
						last = status.state() + " (" + status.message() + ")";
					}
				} finally {
					bundleContext.ungetService(reference);
				}
			}
			Thread.sleep(500);
		}
		throw new AssertionError("publication of '" + providerId + "' never reached " + state + ", last: " + last);
	}

	static ServiceReference<PublicationStatus> statusReference(BundleContext bundleContext,
			String providerId) throws Exception {
		var references = bundleContext.getServiceReferences(PublicationStatus.class,
				"(" + DataAtlasConstants.CONFIG_OBJECT_ID + "=" + providerId + ")");
		return references.isEmpty() ? null : references.iterator().next();
	}

	private static Path extractTestData(BundleContext bundleContext) throws Exception {
		Bundle bundle = bundleContext.getBundle();
		Path target = Files.createTempDirectory("dataatlas-dcat");
		Enumeration<URL> entries = bundle.findEntries("data", "*", true);
		while (entries != null && entries.hasMoreElements()) {
			URL url = entries.nextElement();
			String path = url.getPath();
			if (path.endsWith("/")) {
				continue;
			}
			Path file = target.resolve(path.substring("/data/".length()));
			Files.createDirectories(file.getParent());
			try (InputStream in = url.openStream()) {
				Files.copy(in, file);
			}
		}
		return target;
	}

	/**
	 * The publication's rights holder (data.atlas#20): an agent other than the
	 * publisher, and its contact point as a vcard organization with the plain
	 * e-mail address published as a mailto: IRI.
	 */
	private static void assertRightsHolderAndContact(dcat.DcatResource resource) {
		assertNotNull(resource.getRightsHolder(), "expected a rights holder");
		assertEquals("Rights holding city", resource.getRightsHolder().getName().get(0).getValue());
		assertEquals("https://example.org/city", resource.getRightsHolder().getAbout());
		assertEquals(1, resource.getContactPoint().size(), "expected one contact point");
		vcard.Organization contact = resource.getContactPoint().get(0);
		assertEquals("Open data desk", contact.getFn());
		assertEquals(List.of("mailto:opendata@example.org"), contact.getHasEmail());
		assertEquals(List.of("https://example.org/contact"), contact.getHasURL());
	}
}
