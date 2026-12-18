package au.org.ala.spatial

import grails.testing.gorm.DataTest
import org.apache.tomcat.jdbc.pool.DataSource
import spock.lang.Specification

/**
 * Mapping of SQL results to Fields, Layers and SpatialObjects, through the same connection pool as the application.
 * The pool may wrap a ResultSet in a proxy that only has the JDBC interfaces (tomcat-jdbc 9.0.125 does).
 */
class ResultSetMappingSpec extends Specification implements DataTest {

    DataSource dataSource
    FieldService fieldService
    SpatialObjectsService spatialObjectsService

    Class<?>[] getDomainClassesToMock() {
        [Fields, Layers, SpatialObjects] as Class[]
    }

    def setup() {
        dataSource = new DataSource()
        dataSource.url = 'jdbc:h2:mem:resultSetMapping;DATABASE_TO_UPPER=FALSE;DB_CLOSE_DELAY=-1'
        dataSource.driverClassName = 'org.h2.Driver'
        dataSource.username = 'sa'
        dataSource.password = ''
        dataSource.jdbcInterceptors = 'ConnectionState'

        // not_a_property is in no domain class
        execute('drop table if exists objects', 'drop table if exists fields', 'drop table if exists layers',
                '''create table fields (id varchar(20), name varchar(50), "desc" varchar(50), type char(1),
                    spid varchar(20), enabled boolean, indb boolean, not_a_property varchar(20))''',
                '''create table layers (id bigint, name varchar(50), displayname varchar(50), type varchar(20),
                    displaypath varchar(200), enabled boolean, domain varchar(20), keywords varchar(20),
                    not_a_property varchar(20))''',
                '''create table objects (pid varchar(20), name varchar(50), "desc" varchar(50), fid varchar(20),
                    bbox varchar(50), area_km double precision)''',
                "insert into fields values ('cl22', 'Field name', 'Field desc', 'c', '22', true, true, 'x')",
                "insert into fields values ('cl23', 'Other field', null, 'c', '23', true, false, 'x')",
                "insert into layers values (22, 'layer_name', 'Layer', 'Contextual', '/wms?layers=a&styles=', true, 'Terrestrial', 'key', 'y')",
                "insert into layers values (23, 'other', 'Other', 'Contextual', '/wms?layers=b&styles=', true, null, null, 'y')",
                "insert into objects values ('1', 'Object name', 'Object desc', 'cl22', 'POLYGON EMPTY', 1.5)")

        SpatialConfig config = new SpatialConfig(geoserver: new SpatialConfig.DotGeoserver(url: 'http://geoserver'))
        fieldService = new FieldService(dataSource: dataSource, spatialConfig: config)
        spatialObjectsService = new SpatialObjectsService(dataSource: dataSource, spatialConfig: config)
    }

    def cleanup() {
        dataSource?.close(true)
    }

    private void execute(String... statements) {
        dataSource.connection.withCloseable { c ->
            statements.each { sql -> c.createStatement().withCloseable { it.execute(sql) } }
        }
    }

    def 'getFieldById sets the properties of the field'() {
        when:
        Fields field = fieldService.getFieldById('cl22')

        then:
        field.id == 'cl22'
        field.name == 'Field name'
        field.desc == 'Field desc'
        field.type == 'c'
        field.spid == '22'
        field.enabled
        field.number_of_objects == 1
    }

    def 'getByKeywords separates the columns of fields and layers that have the same name'() {
        when:
        List<Fields> fields = fieldService.getByKeywords('key')

        then:
        fields*.id == ['cl22']
        fields[0].name == 'Field name'
        fields[0].type == 'c'
        fields[0].layer.id == 22
        fields[0].layer.name == 'layer_name'
        fields[0].layer.type == 'Contextual'
        fields[0].layer.domain == 'Terrestrial'
        fields[0].layer.displayname == 'Field name'
        fields[0].layer.displaypath == 'http://geoserver/wms?layers=a&style=cl22'
    }

    def 'getByKeywords returns every match, and nothing when there is none'() {
        expect:
        fieldService.getByKeywords(keywords)*.id == ids

        where:
        keywords  | ids
        null      | ['cl22', 'cl23']
        'nothing' | []
    }

    def 'spatialObjectsFromResult reads featureType only when it is selected'() {
        when:
        List<SpatialObjects> objects = []
        new groovy.sql.Sql(dataSource).query("select pid, name, \"desc\", fid, 'f', bbox, area_km" + extra + ' from objects') { rs ->
            while (rs.next()) {
                objects << spatialObjectsService.spatialObjectsFromResult(rs)
            }
        }

        then:
        objects*.pid == ['1']
        objects[0].area_km == 1.5d
        objects[0].featureType == featureType

        where:
        extra         | featureType
        ''            | null
        ", 'POLYGON'" | 'POLYGON'
    }
}
