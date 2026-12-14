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
    <xsl:apply-templates select="." mode="event_type_request"/>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="data[@name][not(normalize-space(@name) = ('action', 'bytes', 'category', 'client_ip', 'method', 'status', 'time', 'url', 'user'))][descendant-or-self::data/@value[normalize-space(.)]]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @name)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @name, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
  <!-- Rule 'request': every record. Writes a Network/Open event (TypeId Network-WebRequest) from action, client_ip,
       url, category, method, status, bytes. -->
  <xsl:template match="node()" mode="event_type_request">
    <Event>
      <xsl:if test="data[normalize-space(@name)='time']/@value[normalize-space(.)]">
        <EventTime>
          <TimeCreated>
            <xsl:value-of select="stroom:format-date((let $v := (data[normalize-space(@name)='time']/@value)[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ssX')"/>
          </TimeCreated>
        </EventTime>
      </xsl:if>
      <xsl:variable name="client_ip" select="data[normalize-space(@name)='client_ip']/@value[normalize-space(.)]"/>
      <EventSource>
        <System>
          <Name>Web Proxy</Name>
          <Environment>Eval</Environment>
        </System>
        <Generator>proxy</Generator>
        <Device>
          <HostName>proxy01.example.org</HostName>
        </Device>
        <xsl:if test="$client_ip">
          <Client>
            <IPAddress>
              <xsl:value-of select="$client_ip[1]"/>
            </IPAddress>
          </Client>
        </xsl:if>
        <xsl:if test="data[normalize-space(@name)='user']/@value[normalize-space(.)]">
          <User>
            <Id>
              <xsl:value-of select="(data[normalize-space(@name)='user']/@value)[1]"/>
            </Id>
          </User>
        </xsl:if>
      </EventSource>
      <EventDetail>
        <TypeId>Network-WebRequest</TypeId>
        <Description>A web request passed through the proxy</Description>
        <xsl:variable name="action" select="data[normalize-space(@name)='action']/@value[normalize-space(.)]"/>
        <xsl:variable name="category" select="data[normalize-space(@name)='category']/@value[normalize-space(.)]"/>
        <xsl:variable name="url" select="data[normalize-space(@name)='url']/@value[normalize-space(.)]"/>
        <xsl:if test="$client_ip or $url or $category or $action[1] = ('allowed', 'blocked') or $action or data[normalize-space(@name)='method']/@value[normalize-space(.)] or data[normalize-space(@name)='status']/@value[normalize-space(.)] or data[normalize-space(@name)='bytes']/@value[normalize-space(.)]">
          <Network>
            <Open>
              <xsl:if test="$client_ip">
                <Source>
                  <Device>
                    <IPAddress>
                      <xsl:value-of select="$client_ip[1]"/>
                    </IPAddress>
                  </Device>
                </Source>
              </xsl:if>
              <xsl:if test="$url or $category">
                <Destination>
                  <xsl:sequence select="mcp:data('url', $url)"/>
                  <xsl:sequence select="mcp:data('category', $category)"/>
                </Destination>
              </xsl:if>
              <xsl:if test="$action[1] = ('allowed', 'blocked')">
                <Outcome>
                  <Permitted>
                    <xsl:value-of select="if ($action[1] = 'allowed') then 'true' else 'false'"/>
                  </Permitted>
                </Outcome>
              </xsl:if>
              <xsl:sequence select="mcp:data('action', $action)"/>
              <xsl:sequence select="mcp:data('method', data[normalize-space(@name)='method']/@value)"/>
              <xsl:sequence select="mcp:data('status', data[normalize-space(@name)='status']/@value)"/>
              <xsl:sequence select="mcp:data('bytes', data[normalize-space(@name)='bytes']/@value)"/>
            </Open>
          </Network>
        </xsl:if>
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
