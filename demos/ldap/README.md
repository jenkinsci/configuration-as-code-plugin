# configure ldap plugin

## sample configuration

```yaml
jenkins:
  securityRealm:
    ldap:
      configurations:
        - server: ldap.acme.com
          rootDN: dc=acme,dc=fr
          managerDN: "manager"
          managerPasswordSecret: "${LDAP_PASSWORD}"
          userSearch: "(&(objectCategory=User)(sAMAccountName={0}))"
          groupSearchFilter: "(&(cn={0})(objectclass=group))"
          groupMembershipStrategy:
            fromGroupSearch:
              filter: "(&(objectClass=group)(member={0})(|(cn=GROUP_1)(cn=GROUP_2)))"
      cache:
        size: 100
        ttl: 10
      userIdStrategy: CaseInsensitive
      groupIdStrategy: CaseSensitive
```

The `fromGroupSearch` filter must match only the groups the user belongs to. `{0}` is replaced with the user's DN and
`{1}` with the username. Without a membership clause such as `(member={0})`, every user gets every group the filter
matches.

## implementation note

`hudson.security.LDAPSecurityRealm` can be configured using its `@DataBoundConstructor` parameters without any dedicated
adapter code.
It is identified as `ldap` as it implements the `SecurityRealm` extension point, so we can define a "natural" symbol name
for it.
