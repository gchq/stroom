<?xml version='1.0' encoding='UTF-8'?>
<xsl:stylesheet xmlns="event-logging:3" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:stroom="stroom" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:fn="http://www.w3.org/2005/xpath-functions" xmlns:mcp="stroom-mcp:functions" version="3.0" xpath-default-namespace="records:2" exclude-result-prefixes="stroom xs fn mcp">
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
    <xsl:variable name="action" select="data[normalize-space(@name)='action']/@value[normalize-space(.)][not(normalize-space(.) = ('-'))]"/>
    <xsl:choose>
      <xsl:when test="$action = 'allow'">
        <xsl:apply-templates select="." mode="event_type_permitted"/>
      </xsl:when>
      <xsl:when test="$action = 'deny'">
        <xsl:apply-templates select="." mode="event_type_denied"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:apply-templates select="." mode="event_type_other"/>
        <xsl:call-template name="mcp_log_kind">
          <xsl:with-param name="group" select="concat('other|', string-join((string(($action)[1])), '|'))"/>
          <xsl:with-param name="line" select="concat('Caught by rule ''other'': record ', $record-no, ' (', string-join((concat('action=', string(($action)[1]))), ' | '), ')')"/>
        </xsl:call-template>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="data[@name][not(normalize-space(@name) = ('action', 'app', 'dport', 'dst', 'host', 'message', 'msgid', 'pid', 'pri', 'proto', 'src', 'structured', 'time', 'user'))][descendant-or-self::data/@value[normalize-space(.)][not(normalize-space(.) = ('-'))]]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @name)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @name, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
  <!-- mcp_log_kind: a record a rule keeps as Unknown on purpose, or a catch-all rule takes, logged once a stream for
       each kind (the rule and the values the rules test) -->
  <xsl:template name="mcp_log_kind">
    <xsl:param name="group"/>
    <xsl:param name="line"/>
    <xsl:if test="not(string(stroom:get(concat('mcp-kind:', $group))))">
      <xsl:value-of select="stroom:put(concat('mcp-kind:', $group), 'y')"/>
      <xsl:sequence select="stroom:log('INFO', $line)"/>
    </xsl:if>
  </xsl:template>
  <!-- Rule 'permitted': records where action = allow. Writes a Network/Permit event (TypeId from action) from src,
       proto, dst, dport, pri, pid, msgid, structured, action_2, src_2, ... (action_2, src_2, dst_2, dport_2,
       proto_2, user_2 extracted from message). -->
  <xsl:template match="node()" mode="event_type_permitted">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <xsl:apply-templates select="." mode="type_id"/>
        <Network>
          <Permit>
            <Source>
              <xsl:apply-templates select="." mode="device"/>
              <TransportProtocol>
                <xsl:value-of select="if ((data[normalize-space(@name)='proto']/@value)[1] = 'tcp') then 'TCP' else if ((data[normalize-space(@name)='proto']/@value)[1] = 'udp') then 'UDP' else 'Other'"/>
              </TransportProtocol>
              <xsl:variable name="src_2_parts" select="analyze-string(string((data[normalize-space(@name)='message']/@value)[1]), '(?:^|[\s,;])src=([^\s,;&quot;]*)')"/>
              <xsl:sequence select="mcp:data('src_2', $src_2_parts/fn:match//fn:group[@nr=1])"/>
            </Source>
            <xsl:apply-templates select="." mode="destination"/>
            <xsl:apply-templates select="." mode="data_pri_to_proto"/>
          </Permit>
        </Network>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'denied': records where action = deny. Writes a Network/Deny event (TypeId from action) from src, proto,
       dst, dport, pri, pid, msgid, structured, action_2, src_2, ... (action_2, src_2, dst_2, dport_2, proto_2,
       user_2 extracted from message). -->
  <xsl:template match="node()" mode="event_type_denied">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <xsl:apply-templates select="." mode="type_id"/>
        <Network>
          <Deny>
            <Source>
              <xsl:apply-templates select="." mode="device"/>
              <TransportProtocol>
                <xsl:value-of select="if ((data[normalize-space(@name)='proto']/@value)[1] = 'tcp') then 'TCP' else 'Other'"/>
              </TransportProtocol>
              <xsl:variable name="src_2_parts" select="analyze-string(string((data[normalize-space(@name)='message']/@value)[1]), '(?:^|[\s,;])src=([^\s,;&quot;]*)')"/>
              <xsl:sequence select="mcp:data('src_2', $src_2_parts/fn:match//fn:group[@nr=1])"/>
            </Source>
            <xsl:apply-templates select="." mode="destination"/>
            <xsl:apply-templates select="." mode="data_pri_to_proto"/>
          </Deny>
        </Network>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'other': records no other rule matches. Writes an Unknown event (TypeId from action) from pri, pid, msgid,
       structured, proto, action_2, src_2, dst_2, dport_2, proto_2, ... (action_2, src_2, dst_2, dport_2,
       proto_2, user_2 extracted from message). -->
  <xsl:template match="node()" mode="event_type_other">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>
          <xsl:value-of select="if (data[normalize-space(@name)='action']/@value[normalize-space(.)][not(normalize-space(.) = ('-'))]) then (data[normalize-space(@name)='action']/@value)[1] else 'other'"/>
        </TypeId>
        <Unknown>
          <xsl:sequence select="mcp:data('pri', data[normalize-space(@name)='pri']/@value)"/>
          <xsl:sequence select="mcp:data('pid', data[normalize-space(@name)='pid']/@value)"/>
          <xsl:sequence select="mcp:data('msgid', data[normalize-space(@name)='msgid']/@value)"/>
          <xsl:sequence select="mcp:data('structured', data[normalize-space(@name)='structured']/@value)"/>
          <xsl:sequence select="mcp:data('proto', data[normalize-space(@name)='proto']/@value)"/>
          <xsl:variable name="message" select="data[normalize-space(@name)='message']/@value[normalize-space(.)][not(normalize-space(.) = ('-'))]"/>
          <xsl:variable name="action_2_parts" select="analyze-string(string($message[1]), '(?:^|[\s,;])action=([^\s,;&quot;]*)')"/>
          <xsl:sequence select="mcp:data('action_2', $action_2_parts/fn:match//fn:group[@nr=1])"/>
          <xsl:variable name="src_2_parts" select="analyze-string(string($message[1]), '(?:^|[\s,;])src=([^\s,;&quot;]*)')"/>
          <xsl:sequence select="mcp:data('src_2', $src_2_parts/fn:match//fn:group[@nr=1])"/>
          <xsl:variable name="dst_2_parts" select="analyze-string(string($message[1]), '(?:^|[\s,;])dst=([^\s,;&quot;]*)')"/>
          <xsl:sequence select="mcp:data('dst_2', $dst_2_parts/fn:match//fn:group[@nr=1])"/>
          <xsl:variable name="dport_2_parts" select="analyze-string(string($message[1]), '(?:^|[\s,;])dport=([^\s,;&quot;]*)')"/>
          <xsl:sequence select="mcp:data('dport_2', $dport_2_parts/fn:match//fn:group[@nr=1])"/>
          <xsl:variable name="proto_2_parts" select="analyze-string(string($message[1]), '(?:^|[\s,;])proto=([^\s,;&quot;]*)')"/>
          <xsl:sequence select="mcp:data('proto_2', $proto_2_parts/fn:match//fn:group[@nr=1])"/>
          <xsl:variable name="user_2_parts" select="analyze-string(string($message[1]), '(?:^|[\s,;])user=([^\s,;&quot;]*)')"/>
          <xsl:sequence select="mcp:data('user_2', $user_2_parts/fn:match//fn:group[@nr=1])"/>
        </Unknown>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'permitted', 'denied', 'other' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:if test="data[normalize-space(@name)='time']/@value[normalize-space(.)][not(normalize-space(.) = ('-'))]">
      <EventTime>
        <TimeCreated>
          <xsl:value-of select="stroom:format-date((let $v := (data[normalize-space(@name)='time']/@value)[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ss.SSSX')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'permitted', 'denied', 'other' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <System>
        <Name>TODO system name</Name>
        <Environment>TODO e.g. Prod</Environment>
      </System>
      <xsl:if test="data[normalize-space(@name)='app']/@value[normalize-space(.)][not(normalize-space(.) = ('-'))]">
        <Generator>
          <xsl:value-of select="(data[normalize-space(@name)='app']/@value)[1]"/>
        </Generator>
      </xsl:if>
      <xsl:if test="data[normalize-space(@name)='host']/@value[normalize-space(.)][not(normalize-space(.) = ('-'))]">
        <Device>
          <HostName>
            <xsl:value-of select="(data[normalize-space(@name)='host']/@value)[1]"/>
          </HostName>
        </Device>
      </xsl:if>
      <xsl:if test="data[normalize-space(@name)='src']/@value[normalize-space(.)][not(normalize-space(.) = ('-'))]">
        <Client>
          <IPAddress>
            <xsl:value-of select="(data[normalize-space(@name)='src']/@value)[1]"/>
          </IPAddress>
        </Client>
      </xsl:if>
      <xsl:variable name="dport" select="data[normalize-space(@name)='dport']/@value[normalize-space(.)][not(normalize-space(.) = ('-'))]"/>
      <xsl:variable name="dst" select="data[normalize-space(@name)='dst']/@value[normalize-space(.)][not(normalize-space(.) = ('-'))]"/>
      <xsl:if test="$dst or $dport">
        <Server>
          <xsl:if test="$dst">
            <IPAddress>
              <xsl:value-of select="$dst[1]"/>
            </IPAddress>
          </xsl:if>
          <xsl:if test="$dport">
            <Port>
              <xsl:value-of select="$dport[1]"/>
            </Port>
          </xsl:if>
        </Server>
      </xsl:if>
      <xsl:if test="data[normalize-space(@name)='user']/@value[normalize-space(.)][not(normalize-space(.) = ('-'))]">
        <User>
          <Id>
            <xsl:value-of select="(data[normalize-space(@name)='user']/@value)[1]"/>
          </Id>
        </User>
      </xsl:if>
    </EventSource>
  </xsl:template>
  <!-- type_id: shared by the rules 'permitted', 'denied' -->
  <xsl:template match="node()" mode="type_id">
    <xsl:if test="data[normalize-space(@name)='action']/@value[normalize-space(.)][not(normalize-space(.) = ('-'))]">
      <TypeId>
        <xsl:value-of select="(data[normalize-space(@name)='action']/@value)[1]"/>
      </TypeId>
    </xsl:if>
  </xsl:template>
  <!-- device: shared by the rules 'permitted', 'denied' -->
  <xsl:template match="node()" mode="device">
    <xsl:if test="data[normalize-space(@name)='src']/@value[normalize-space(.)][not(normalize-space(.) = ('-'))]">
      <Device>
        <IPAddress>
          <xsl:value-of select="(data[normalize-space(@name)='src']/@value)[1]"/>
        </IPAddress>
      </Device>
    </xsl:if>
  </xsl:template>
  <!-- destination: shared by the rules 'permitted', 'denied' -->
  <xsl:template match="node()" mode="destination">
    <xsl:variable name="dst_2_parts" select="analyze-string(string((data[normalize-space(@name)='message']/@value)[1]), '(?:^|[\s,;])dst=([^\s,;&quot;]*)')"/>
    <xsl:variable name="dport" select="data[normalize-space(@name)='dport']/@value[normalize-space(.)][not(normalize-space(.) = ('-'))]"/>
    <xsl:variable name="dst" select="data[normalize-space(@name)='dst']/@value[normalize-space(.)][not(normalize-space(.) = ('-'))]"/>
    <xsl:if test="$dst or $dport or $dst_2_parts/fn:match//fn:group[@nr=1][normalize-space(.)][not(normalize-space(.) = ('-'))]">
      <Destination>
        <xsl:if test="$dst">
          <Device>
            <IPAddress>
              <xsl:value-of select="$dst[1]"/>
            </IPAddress>
          </Device>
        </xsl:if>
        <xsl:if test="$dport">
          <Port>
            <xsl:value-of select="$dport[1]"/>
          </Port>
        </xsl:if>
        <xsl:sequence select="mcp:data('dst_2', $dst_2_parts/fn:match//fn:group[@nr=1])"/>
      </Destination>
    </xsl:if>
  </xsl:template>
  <!-- data_pri_to_proto: shared by the rules 'permitted', 'denied' -->
  <xsl:template match="node()" mode="data_pri_to_proto">
    <xsl:sequence select="mcp:data('pri', data[normalize-space(@name)='pri']/@value)"/>
    <xsl:sequence select="mcp:data('pid', data[normalize-space(@name)='pid']/@value)"/>
    <xsl:sequence select="mcp:data('msgid', data[normalize-space(@name)='msgid']/@value)"/>
    <xsl:sequence select="mcp:data('structured', data[normalize-space(@name)='structured']/@value)"/>
    <xsl:variable name="message" select="data[normalize-space(@name)='message']/@value[normalize-space(.)][not(normalize-space(.) = ('-'))]"/>
    <xsl:variable name="action_2_parts" select="analyze-string(string($message[1]), '(?:^|[\s,;])action=([^\s,;&quot;]*)')"/>
    <xsl:sequence select="mcp:data('action_2', $action_2_parts/fn:match//fn:group[@nr=1])"/>
    <xsl:variable name="dport_2_parts" select="analyze-string(string($message[1]), '(?:^|[\s,;])dport=([^\s,;&quot;]*)')"/>
    <xsl:sequence select="mcp:data('dport_2', $dport_2_parts/fn:match//fn:group[@nr=1])"/>
    <xsl:variable name="proto_2_parts" select="analyze-string(string($message[1]), '(?:^|[\s,;])proto=([^\s,;&quot;]*)')"/>
    <xsl:sequence select="mcp:data('proto_2', $proto_2_parts/fn:match//fn:group[@nr=1])"/>
    <xsl:variable name="user_2_parts" select="analyze-string(string($message[1]), '(?:^|[\s,;])user=([^\s,;&quot;]*)')"/>
    <xsl:sequence select="mcp:data('user_2', $user_2_parts/fn:match//fn:group[@nr=1])"/>
    <xsl:sequence select="mcp:data('proto', data[normalize-space(@name)='proto']/@value)"/>
  </xsl:template>
  <xsl:function name="mcp:data" as="element()?">
    <!-- A Data entry, Name and Value, when the value is present (not blank, nor -) -->
    <xsl:param name="name" as="xs:string"/>
    <xsl:param name="value" as="item()*"/>
    <xsl:if test="exists($value[normalize-space(.)][not(normalize-space(.) = ('-'))])">
      <Data Name="{$name}" Value="{$value[1]}"/>
    </xsl:if>
  </xsl:function>
</xsl:stylesheet>
