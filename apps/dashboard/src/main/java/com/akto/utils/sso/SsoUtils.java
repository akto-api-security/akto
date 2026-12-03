package com.akto.utils.sso;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import javax.servlet.http.HttpServletRequest;

import org.bson.conversions.Bson;

import com.akto.dao.ConfigsDao;
import com.akto.dao.SSOConfigsDao;
import com.akto.dao.UsersDao;
import com.akto.dao.context.Context;
import com.akto.dto.Config.ConfigType;
import com.akto.dto.Config.OktaConfig;
import com.akto.dto.Config.OneLoginOidcConfig;
import com.akto.dto.User;
import com.akto.dto.sso.SAMLConfig;
import com.akto.util.Constants;
import com.akto.util.DashboardMode;
import com.akto.utils.CustomHttpsWrapper;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;

public class SsoUtils {
    
    public static String getQueryString(Map<String,String> paramMap){
        return paramMap.entrySet().stream()
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(Collectors.joining("&"));
    }

    public static boolean isAnySsoActive(int accountId){
        String configId = String.valueOf(accountId);
        long count = SSOConfigsDao.instance.count(Filters.eq(Constants.ID, configId));
        return count > 0;
    }
    
    public static boolean isAnySsoActive(){
        int accountId = Context.accountId.get();
        String oktaIdString = OktaConfig.getOktaId(accountId);
        String oneLoginOidcIdString = OneLoginOidcConfig.getConfigId(accountId);
        if(DashboardMode.isMetered() && !DashboardMode.isOnPremDeployment()){
            if(!isAnySsoActive(accountId)){
                return ConfigsDao.instance.count(Filters.or(
                    Filters.and(
                        Filters.eq(Constants.ID, oktaIdString),
                        Filters.eq(OktaConfig.ACCOUNT_ID, accountId)
                    ),
                    Filters.eq(Constants.ID, oneLoginOidcIdString)
                )) > 0;
            }else{
                return true;
            }
        }else{
            List<String> ssoList = Arrays.asList(oktaIdString, oneLoginOidcIdString, "GITHUB-ankush", "AZURE-ankush");
            Bson filter = Filters.in("_id", ssoList);
            accountId = Context.accountId.get() != null ? Context.accountId.get() : 1_000_000;
            return ConfigsDao.instance.count(filter) > 0 || isAnySsoActive(accountId);
        }
    }

    public static HttpServletRequest getWrappedRequest(HttpServletRequest servletRequest, ConfigType configType, int accountId){
        String requestUri = servletRequest.getRequestURL().toString();
        String savedRequestUri = CustomSamlSettings.getInstance(configType, accountId).getSamlConfig().getAcsUrl();
        
        if(requestUri.equals(savedRequestUri)){
            return servletRequest;
        }
        String tempRequestUri = requestUri.substring(7);
        String tempSavedRequestUri = savedRequestUri.substring(8);
        
        if(tempRequestUri.equals(tempSavedRequestUri)){
            return new CustomHttpsWrapper(servletRequest);
        }else{
            return servletRequest;
        }
    }

    public static SAMLConfig findSAMLConfig(ConfigType configType, int accountId){
        String idString = String.valueOf(accountId);
        SAMLConfig config = (SAMLConfig) SSOConfigsDao.instance.findOne(
            Filters.and(
                Filters.eq(Constants.ID, idString),
                Filters.eq("configType", configType.name())
            )
        );
        return config;
    }

    // After an SSO integration is removed: log the account's users out and forget their sign-up through it
    public static void logoutUsersOfRemovedSso(int accountId, ConfigType configType) {
        for (Object obj : UsersDao.instance.getAllUsersInfoForTheAccount(accountId)) {
            BasicDBObject detailsObj = (BasicDBObject) obj;
            UsersDao.instance.updateOne("login", detailsObj.getString(User.LOGIN), Updates.set("refreshTokens", new ArrayList<>()));
            UsersDao.instance.updateOne("login", detailsObj.getString(User.LOGIN), Updates.unset("signupInfoMap." + configType.name()));
        }
    }
}
