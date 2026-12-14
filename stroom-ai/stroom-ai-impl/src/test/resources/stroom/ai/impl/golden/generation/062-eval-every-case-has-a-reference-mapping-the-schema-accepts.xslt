<?xml version='1.0' encoding='UTF-8'?>
<xsl:stylesheet xmlns="event-logging:3" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:stroom="stroom" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:mcp="stroom-mcp:functions" version="3.0" xpath-default-namespace="records:2" exclude-result-prefixes="stroom xs mcp">
  <!-- Fields of the source no rule reads are logged (WARN, once a stream) to the Error stream: false() to stop it
       (the mapping's log_unmapped_fields) -->
  <xsl:variable name="log_unmapped_fields" as="xs:boolean" select="true()"/>
  <xsl:template match="records">
    <Events Version="4.1.0" xsi:schemaLocation="event-logging:3 file://event-logging-v4.1.0.xsd">
      <xsl:apply-templates select="record" mode="event"/>
    </Events>
  </xsl:template>
  <xsl:template match="*" mode="event">
    <xsl:variable name="record-no" select="stroom:record-no()"/>
    <xsl:sequence select="$record-no[string(.) = '#']"/>
    <!-- Fields of the record no rule reads are logged (mcp_unread_fields) -->
    <xsl:call-template name="mcp_unread_fields"/>
    <xsl:variable name="change" select="data[normalize-space(@name)='change']/@value[normalize-space(.)]"/>
    <xsl:choose>
      <xsl:when test="$change = 'joiner'">
        <xsl:apply-templates select="." mode="event_type_joiner"/>
      </xsl:when>
      <xsl:when test="$change = 'mover'">
        <xsl:apply-templates select="." mode="event_type_mover"/>
      </xsl:when>
      <xsl:when test="$change = 'leaver'">
        <xsl:apply-templates select="." mode="event_type_leaver"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:sequence select="stroom:log('WARN', concat('No event mapping matched record ', $record-no, ' (', string-join((concat('change=', string(($change)[1]))), ' | '), ')'))"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="data[@name][not(normalize-space(@name) = ('change', 'changed_by', 'department', 'employee_id', 'employee_name', 'time'))][descendant-or-self::data/@value[normalize-space(.)]]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @name)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @name, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
  <!-- Rule 'joiner': records where change = joiner. Writes a Create event (TypeId Create-Employee) from change,
       employee_id, employee_name, department. -->
  <xsl:template match="node()" mode="event_type_joiner">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Create-Employee</TypeId>
        <Description>An employee joined</Description>
        <xsl:if test="data[normalize-space(@name)='employee_id']/@value[normalize-space(.)] or data[normalize-space(@name)='employee_name']/@value[normalize-space(.)] or data[normalize-space(@name)='department']/@value[normalize-space(.)] or data[normalize-space(@name)='change']/@value[normalize-space(.)]">
          <Create>
            <xsl:apply-templates select="." mode="user"/>
            <xsl:sequence select="mcp:data('change', data[normalize-space(@name)='change']/@value)"/>
          </Create>
        </xsl:if>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'mover': records where change = mover. Writes an Update event (TypeId Update-Employee) from change,
       employee_id, employee_name, department. -->
  <xsl:template match="node()" mode="event_type_mover">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Update-Employee</TypeId>
        <Description>An employee moved</Description>
        <xsl:variable name="department" select="data[normalize-space(@name)='department']/@value[normalize-space(.)]"/>
        <xsl:variable name="employee_name" select="data[normalize-space(@name)='employee_name']/@value[normalize-space(.)]"/>
        <xsl:variable name="employee_id" select="data[normalize-space(@name)='employee_id']/@value[normalize-space(.)]"/>
        <xsl:if test="$employee_id or $employee_name or $department or data[normalize-space(@name)='change']/@value[normalize-space(.)]">
          <Update>
            <xsl:if test="$employee_id or $employee_name or $department">
              <After>
                <User>
                  <xsl:if test="$employee_id">
                    <Id>
                      <xsl:value-of select="$employee_id[1]"/>
                    </Id>
                  </xsl:if>
                  <xsl:if test="$employee_name">
                    <Name>
                      <xsl:value-of select="$employee_name[1]"/>
                    </Name>
                  </xsl:if>
                  <xsl:sequence select="mcp:data('department', $department)"/>
                </User>
              </After>
            </xsl:if>
            <xsl:sequence select="mcp:data('change', data[normalize-space(@name)='change']/@value)"/>
          </Update>
        </xsl:if>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'leaver': records where change = leaver. Writes a Delete event (TypeId Delete-Employee) from change,
       employee_id, employee_name, department. -->
  <xsl:template match="node()" mode="event_type_leaver">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Delete-Employee</TypeId>
        <Description>An employee left</Description>
        <xsl:if test="data[normalize-space(@name)='employee_id']/@value[normalize-space(.)] or data[normalize-space(@name)='employee_name']/@value[normalize-space(.)] or data[normalize-space(@name)='department']/@value[normalize-space(.)] or data[normalize-space(@name)='change']/@value[normalize-space(.)]">
          <Delete>
            <xsl:apply-templates select="." mode="user"/>
            <xsl:sequence select="mcp:data('change', data[normalize-space(@name)='change']/@value)"/>
          </Delete>
        </xsl:if>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'joiner', 'mover', 'leaver' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:if test="data[normalize-space(@name)='time']/@value[normalize-space(.)]">
      <EventTime>
        <TimeCreated>
          <xsl:value-of select="stroom:format-date((let $v := (data[normalize-space(@name)='time']/@value)[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ssX')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'joiner', 'mover', 'leaver' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <System>
        <Name>HR System</Name>
        <Environment>Eval</Environment>
      </System>
      <Generator>hr-export</Generator>
      <Device>
        <HostName>hr01.example.org</HostName>
      </Device>
      <xsl:if test="data[normalize-space(@name)='changed_by']/@value[normalize-space(.)]">
        <User>
          <Id>
            <xsl:value-of select="(data[normalize-space(@name)='changed_by']/@value)[1]"/>
          </Id>
        </User>
      </xsl:if>
    </EventSource>
  </xsl:template>
  <!-- user: shared by the rules 'joiner', 'leaver' -->
  <xsl:template match="node()" mode="user">
    <xsl:variable name="employee_name" select="data[normalize-space(@name)='employee_name']/@value[normalize-space(.)]"/>
    <xsl:variable name="employee_id" select="data[normalize-space(@name)='employee_id']/@value[normalize-space(.)]"/>
    <xsl:if test="$employee_id or $employee_name or data[normalize-space(@name)='department']/@value[normalize-space(.)]">
      <User>
        <xsl:if test="$employee_id">
          <Id>
            <xsl:value-of select="$employee_id[1]"/>
          </Id>
        </xsl:if>
        <xsl:if test="$employee_name">
          <Name>
            <xsl:value-of select="$employee_name[1]"/>
          </Name>
        </xsl:if>
        <xsl:sequence select="mcp:data('department', data[normalize-space(@name)='department']/@value)"/>
      </User>
    </xsl:if>
  </xsl:template>
  <xsl:function name="mcp:data" as="element()?">
    <!-- A Data entry, Name and Value, when the value is present (not blank) -->
    <xsl:param name="name" as="xs:string"/>
    <xsl:param name="value" as="item()*"/>
    <xsl:if test="exists($value[normalize-space(.)])">
      <Data Name="{$name}" Value="{$value[1]}"/>
    </xsl:if>
  </xsl:function>
</xsl:stylesheet>
