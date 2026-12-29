/* SPDX-License-Identifier: Apache-2.0 */
package wearhyst;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.SchemaFactory;
import org.junit.Test;
import org.xml.sax.SAXException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public final class ValidatorSchemaTest {
    private static final String XSD = """
        <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"
                   xmlns:vc="http://www.w3.org/2007/XMLSchema-versioning" vc:minVersion="1.1">
          <xs:element name="item">
            <xs:complexType>
              <xs:attribute name="start" type="xs:int" use="required"/>
              <xs:attribute name="end" type="xs:int" use="required"/>
              <xs:assert test="@end ge @start"/>
            </xs:complexType>
          </xs:element>
          <xs:element name="duration">
            <xs:complexType>
              <xs:attribute name="wait" type="xs:dayTimeDuration" use="required"/>
              <xs:assert test="@wait ge xs:dayTimeDuration('PT0S')"/>
            </xs:complexType>
          </xs:element>
        </xs:schema>
        """;

    private static DOMSource dom(String xml) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return new DOMSource(factory.newDocumentBuilder().parse(
            new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    public void xsd11AssertionsAreEvaluatedNotSkipped() throws Exception {
        var factory = SchemaFactory.newInstance("http://www.w3.org/XML/XMLSchema/v1.1");
        assertEquals("org.apache.xerces.jaxp.validation.XMLSchema11Factory",
            factory.getClass().getName());
        var schema = factory.newSchema(new StreamSource(new StringReader(XSD)));
        schema.newValidator().validate(dom("<item start='4' end='5'/>"));
        try {
            schema.newValidator().validate(dom("<item start='5' end='4'/>"));
            fail("invalid assertion accepted");
        } catch (SAXException expected) {
            // The assertion, not malformed XML, must reject the element.
            assertTrue(expected.getMessage().contains("cvc-assertion"));
        }
        schema.newValidator().validate(dom("<duration wait='PT5S'/>"));
        try {
            schema.newValidator().validate(dom("<duration wait='-PT1S'/>"));
            fail("invalid duration accepted");
        } catch (SAXException expected) {
            assertTrue(expected.getMessage().contains("cvc-assertion"));
        }
    }
}
