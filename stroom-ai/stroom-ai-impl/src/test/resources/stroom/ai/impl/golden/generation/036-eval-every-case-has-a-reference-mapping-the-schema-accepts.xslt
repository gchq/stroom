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
    <xsl:call-template name="mcp_unread_fields"/>
    <xsl:apply-templates select="." mode="event_type_sudo_command"/>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="data[@name][not(normalize-space(@name) = ('args', 'command', 'host', 'pwd', 'runas', 'time', 'user'))][descendant-or-self::data/@value[normalize-space(.)]]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @name)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @name, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
  <!-- Rule 'sudo command': every record. Writes a Process event (TypeId Process-Sudo) from command, args, pwd. -->
  <xsl:template match="node()" mode="event_type_sudo_command">
    <Event>
      <xsl:variable name="event_time_time_created" select="concat('2026 ', replace(data[@name='time']/@value, '  ', ' '))[normalize-space(.)]"/>
      <xsl:if test="exists($event_time_time_created)">
        <EventTime>
          <TimeCreated>
            <xsl:if test="count($event_time_time_created) gt 1">
              <xsl:sequence select="stroom:log('WARN', concat('Several values (', count($event_time_time_created), ') for ', 'EventTime/TimeCreated, only the first written (repeat: true writes each): record ', stroom:record-no()))"/>
            </xsl:if>
            <xsl:value-of select="stroom:format-date((let $v := $event_time_time_created[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy MMM d HH:mm:ss', 'UTC')"/>
          </TimeCreated>
        </EventTime>
      </xsl:if>
      <EventSource>
        <System>
          <Name>Web</Name>
          <Environment>Eval</Environment>
        </System>
        <Generator>sudo</Generator>
        <xsl:if test="data[normalize-space(@name)='host']/@value[normalize-space(.)]">
          <Device>
            <HostName>
              <xsl:value-of select="(data[normalize-space(@name)='host']/@value)[1]"/>
            </HostName>
          </Device>
        </xsl:if>
        <xsl:if test="data[normalize-space(@name)='user']/@value[normalize-space(.)]">
          <User>
            <Id>
              <xsl:value-of select="(data[normalize-space(@name)='user']/@value)[1]"/>
            </Id>
          </User>
        </xsl:if>
        <xsl:if test="data[normalize-space(@name)='runas']/@value[normalize-space(.)]">
          <RunAs>
            <Id>
              <xsl:value-of select="(data[normalize-space(@name)='runas']/@value)[1]"/>
            </Id>
          </RunAs>
        </xsl:if>
      </EventSource>
      <EventDetail>
        <TypeId>Process-Sudo</TypeId>
        <Description>A user ran a command as another user with sudo</Description>
        <Process>
          <Action>Execute</Action>
          <Type>Application</Type>
          <xsl:if test="data[normalize-space(@name)='command']/@value[normalize-space(.)]">
            <Command>
              <xsl:value-of select="(data[normalize-space(@name)='command']/@value)[1]"/>
            </Command>
          </xsl:if>
          <xsl:if test="data[normalize-space(@name)='args']/@value[normalize-space(.)]">
            <Arguments>
              <xsl:value-of select="(data[normalize-space(@name)='args']/@value)[1]"/>
            </Arguments>
          </xsl:if>
          <xsl:sequence select="mcp:data('working_directory', data[normalize-space(@name)='pwd']/@value)"/>
        </Process>
      </EventDetail>
    </Event>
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
