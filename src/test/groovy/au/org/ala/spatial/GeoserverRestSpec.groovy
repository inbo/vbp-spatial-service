package au.org.ala.spatial

import au.org.ala.spatial.dto.TaskWrapper
import au.org.ala.spatial.process.InitGeoserver
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer
import grails.converters.JSON
import grails.testing.services.ServiceUnitTest
import spock.lang.Specification
import spock.lang.TempDir

import java.util.concurrent.CopyOnWriteArrayList

/**
 * The REST calls made to GeoServer, against a stub that is as strict as GeoServer 3: a trailing slash is a 404.
 */
class GeoserverRestSpec extends Specification implements ServiceUnitTest<PublishService> {

    @TempDir
    File dir

    HttpServer server
    SpatialConfig spatialConfig
    List<String> requests = new CopyOnWriteArrayList<>()
    // "METHOD /path" of requests the stub rejects with a 400
    Set<String> rejected = []

    @Override
    Set<String> getIncludePlugins() {
        ['core', 'eventBus', 'converters'].toSet()
    }

    def setup() {
        server = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
        server.createContext('/', { HttpExchange exchange ->
            String path = exchange.requestURI.path - '/geoserver'
            String request = exchange.requestMethod + ' ' + path
            exchange.requestBody.bytes
            requests.add(request)
            int status = exchange.requestMethod == 'POST' ? 201 : 200
            if (path.endsWith('/') || path.contains('//')) {
                status = 404
            } else if (request in rejected) {
                status = 400
            } else if (exchange.requestMethod == 'PUT' && path.contains('/external.')) {
                status = 201
            }
            byte[] body = '<values></values>'.bytes
            exchange.sendResponseHeaders(status, body.length)
            exchange.responseBody.write(body)
            exchange.close()
        } as HttpHandler)
        server.start()

        spatialConfig = new SpatialConfig()
        spatialConfig.data = new SpatialConfig.DotDir()
        spatialConfig.data.dir = dir.path
        spatialConfig.geoserver = new SpatialConfig.DotGeoserver()
        spatialConfig.geoserver.url = "http://127.0.0.1:${server.address.port}/geoserver"
        spatialConfig.geoserver.username = 'admin'
        spatialConfig.geoserver.password = 'geoserver'
        spatialConfig.geoserver.canDeploy = true
        spatialConfig.geoserver.spatialservice = new SpatialConfig.SpatialService()
        spatialConfig.geoserver.spatialservice.colocated = true

        service.spatialConfig = spatialConfig
        service.manageLayersService = new ManageLayersService(spatialConfig: spatialConfig)
        service.fieldService = Stub(FieldService) { getFieldById(_, _) >> null }
        service.layerService = Stub(LayerService)

        new File(dir, 'layer').mkdirs()
    }

    def cleanup() {
        server.stop(0)
    }

    private OutputParameter layerFiles(String name, String... extensions) {
        extensions.each { new File(dir, "layer/${name}.${it}").text = 'x' }
        new OutputParameter(name: 'layers', file: (["/layer/${name}.${extensions[0]}".toString()] as JSON).toString())
    }

    def "a geotiff is published with its style"() {
        when:
        def errors = service.layerToGeoserver(layerFiles('grid', 'tif', 'sld'), dir.path)

        then:
        errors.isEmpty()
        requests.containsAll(['POST /rest/styles', 'PUT /rest/styles/grid', 'PUT /rest/layers/ALA:grid'])
    }

    def "a shapefile is published with the style next to it"() {
        when:
        def errors = service.layerToGeoserver(layerFiles('areas', 'shp', 'sld'), dir.path)

        then:
        errors.isEmpty()
        requests.containsAll(['POST /rest/styles', 'PUT /rest/styles/areas', 'PUT /rest/layers/ALA:areas'])
    }

    def "a #type layer does not get a style that failed to upload"() {
        given:
        rejected = ['PUT /rest/styles/bad']

        when:
        def errors = service.layerToGeoserver(layerFiles('bad', type, 'sld'), dir.path)

        then:
        errors.values().any { it.startsWith('400') }
        !requests.contains('PUT /rest/layers/ALA:bad')

        where:
        type << ['tif', 'shp']
    }

    def "a style output is created and uploaded"() {
        given:
        layerFiles('field', 'sld')

        when:
        def errors = service.addStyle(new OutputParameter(name: 'sld', file: (['/layer/field.sld'] as JSON).toString()), dir.path)

        then:
        errors.isEmpty()
        requests == ['POST /rest/styles', 'PUT /rest/styles/field']
    }

    def "the scale layout is uploaded to the directory GeoServer reads layouts from"() {
        given:
        def process = new InitGeoserver(geoserverUrl: spatialConfig.geoserver.url, username: 'admin', password: 'geoserver')
        process.taskWrapper = new TaskWrapper(task: new Task(history: [:]))

        when:
        process.uploadLayoutFiles()

        then:
        requests == ['PUT /rest/resource/layouts/scale.xml']
    }

    def "fixLayerStyles creates the outline style"() {
        given:
        def manageLayersService = new ManageLayersService(spatialConfig: spatialConfig)
        manageLayersService.fieldService = Stub(FieldService) { getFieldsByCriteria(_) >> [] }

        when:
        manageLayersService.fixLayerStyles()

        then:
        requests == ['POST /rest/styles', 'PUT /rest/styles/outline']
    }
}
