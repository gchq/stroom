<?xml version='1.0' encoding='UTF-8'?>
<xsl:stylesheet xmlns="event-logging:3" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:stroom="stroom" xmlns:xs="http://www.w3.org/2001/XMLSchema" version="3.0" xpath-default-namespace="http://www.w3.org/2013/XSL/json" exclude-result-prefixes="stroom xs">
  <!-- Fields of the source no rule reads are logged (WARN, once a stream) to the Error stream: false() to stop it
       (the mapping's log_unmapped_fields) -->
  <xsl:variable name="log_unmapped_fields" as="xs:boolean" select="true()"/>
  <xsl:template match="/">
    <Events Version="4.1.0" xsi:schemaLocation="event-logging:3 file://event-logging-v4.1.0.xsd">
      <xsl:apply-templates select="/array/map | /map/array/map" mode="event"/>
    </Events>
  </xsl:template>
  <xsl:template match="*" mode="event">
    <xsl:call-template name="mcp_unread_fields"/>
    <xsl:apply-templates select="." mode="event_type_process_start"/>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="*[@key][not(normalize-space(@key) = ('@timestamp', 'args', 'executable', 'host', 'ip', 'name', 'pid', 'process', 'user'))][normalize-space(string(.))]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @key)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @key, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
      <xsl:variable name="mcp_record" select="."/>
      <xsl:variable name="mcp_read" as="xs:string*" select="('@timestamp', 'host.ip', 'host.name', 'process.args', 'process.executable', 'process.pid', 'user.name')"/>
      <xsl:for-each select="*[normalize-space(@key) = ('host', 'process', 'user')]//*[not(*)][normalize-space(.)]">
        <xsl:variable name="mcp_path" select="replace(string-join(for $k in ancestor-or-self::*[@key][. &gt;&gt; $mcp_record]/normalize-space(@key) return if ($k = '' or contains($k, '.') or contains($k, '/') or starts-with($k, '[') or contains($k, &quot;['&quot;)) then concat(&quot;['&quot;, replace($k, &quot;'&quot;, &quot;''&quot;), &quot;']&quot;) else concat('.', $k), ''), '^\.', '')"/>
        <xsl:if test="not(some $read in $mcp_read satisfies ($mcp_path = $read or starts-with($mcp_path, concat($read, '.')) or starts-with($mcp_path, concat($read, &quot;['&quot;))))">
          <xsl:variable name="mcp_unread" select="concat('mcp-unread:', $mcp_path)"/>
          <xsl:if test="not(string(stroom:get($mcp_unread)))">
            <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
            <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', $mcp_path, ' (map it, or list it in ignored_fields to leave it out)'))"/>
          </xsl:if>
        </xsl:if>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
  <!-- Rule 'process start': every record. Writes a Process event (TypeId Process-Start) from process.executable,
       process.args, process.pid. -->
  <xsl:template match="node()" mode="event_type_process_start">
    <Event>
      <xsl:if test="*[normalize-space(@key)='@timestamp'][normalize-space(.)]">
        <EventTime>
          <TimeCreated>
            <xsl:value-of select="stroom:format-date((let $v := (*[normalize-space(@key)='@timestamp'])[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ss.SSSX')"/>
          </TimeCreated>
        </EventTime>
      </xsl:if>
      <EventSource>
        <System>
          <Name>EDR</Name>
          <Environment>Eval</Environment>
        </System>
        <Generator>edr-agent</Generator>
        <xsl:variable name="host_ip" select="*[normalize-space(@key)='host']/*[normalize-space(@key)='ip'][normalize-space(.)]"/>
        <xsl:variable name="host_name" select="*[normalize-space(@key)='host']/*[normalize-space(@key)='name'][normalize-space(.)]"/>
        <xsl:if test="$host_name or $host_ip">
          <Device>
            <xsl:if test="$host_name">
              <HostName>
                <xsl:value-of select="$host_name[1]"/>
              </HostName>
            </xsl:if>
            <xsl:if test="$host_ip">
              <IPAddress>
                <xsl:value-of select="$host_ip[1]"/>
              </IPAddress>
            </xsl:if>
          </Device>
        </xsl:if>
        <xsl:if test="*[normalize-space(@key)='user']/*[normalize-space(@key)='name'][normalize-space(.)]">
          <User>
            <Id>
              <xsl:value-of select="(*[normalize-space(@key)='user']/*[normalize-space(@key)='name'])[1]"/>
            </Id>
          </User>
        </xsl:if>
      </EventSource>
      <EventDetail>
        <TypeId>Process-Start</TypeId>
        <Description>A process was started on a workstation</Description>
        <Process>
          <Action>Execute</Action>
          <Type>Application</Type>
          <xsl:if test="*[normalize-space(@key)='process']/*[normalize-space(@key)='executable'][normalize-space(.)]">
            <Command>
              <xsl:value-of select="(*[normalize-space(@key)='process']/*[normalize-space(@key)='executable'])[1]"/>
            </Command>
          </xsl:if>
          <xsl:if test="*[normalize-space(@key)='process']/*[normalize-space(@key)='args'][normalize-space(.)]">
            <Arguments>
              <xsl:value-of select="(*[normalize-space(@key)='process']/*[normalize-space(@key)='args'])[1]"/>
            </Arguments>
          </xsl:if>
          <xsl:if test="*[normalize-space(@key)='process']/*[normalize-space(@key)='pid'][normalize-space(.)]">
            <ProcessId>
              <xsl:value-of select="(*[normalize-space(@key)='process']/*[normalize-space(@key)='pid'])[1]"/>
            </ProcessId>
          </xsl:if>
        </Process>
      </EventDetail>
    </Event>
  </xsl:template>
</xsl:stylesheet>
