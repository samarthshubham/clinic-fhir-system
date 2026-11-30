"""Write the demo fragment in HAPI 8.12's LOINC distribution format."""

import csv
import io
import json
import sys
import zipfile
from xml.etree import ElementTree as ET


# The importer expects these tables even for a subset with no related rows.
ACCESSORY_TABLES = (
    'AnswerFile/AnswerList',
    'AnswerFile/LoincAnswerListLink',
    'DocumentOntology/DocumentOntology',
    'GroupFile/Group',
    'GroupFile/GroupLoincTerms',
    'GroupFile/ParentGroup',
    'ImagingDocuments/ImagingDocumentCodes',
    'LoincIeeeMedicalDeviceCodeMappingTable/LoincIeeeMedicalDeviceCodeMappingTable',
    'LoincRsnaRadiologyPlaybook/LoincRsnaRadiologyPlaybook',
    'LoincUniversalLabOrdersValueSet/LoincUniversalLabOrdersValueSet',
    'MultiAxialHierarchy/MultiAxialHierarchy',
    'PartFile/Part',
    'PartFile/LoincPartLink_Primary',
    'PartFile/PartRelatedCodeMapping',
)


def distribution(source, output):
    system = ET.Element('CodeSystem', xmlns='http://hl7.org/fhir')
    for field in ('url', 'version', 'name', 'title', 'status', 'description', 'copyright'):
        ET.SubElement(system, field, value=source[field])
    ET.SubElement(system, 'content', value='not-present')
    prop = ET.SubElement(system, 'property')
    ET.SubElement(prop, 'code', value='SCALE_TYP')
    ET.SubElement(prop, 'type', value='string')
    table = io.StringIO(newline='')
    rows = csv.writer(table)
    rows.writerow(['LOINC_NUM', 'LONG_COMMON_NAME', 'SHORTNAME', 'CONSUMER_NAME', 'SCALE_TYP'])
    for term in source['concept']:
        scale = next(p['valueString'] for p in term['property'] if p['code'] == 'SCALE_TYP')
        rows.writerow([term['code'], term['display'], '', '', scale])
    with zipfile.ZipFile(output, 'w', zipfile.ZIP_DEFLATED) as archive:
        archive.writestr('loinc.xml', ET.tostring(system, encoding='utf-8'))
        archive.writestr('LoincTable/Loinc.csv', table.getvalue())
        for path in ACCESSORY_TABLES:
            archive.writestr(f'AccessoryFiles/{path}.csv', '')


if __name__ == '__main__':
    distribution(json.load(sys.stdin), sys.stdout.buffer)
